;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.agent-environment-readiness.classifier-test
  (:require
   [ai.miniforge.agent-environment-readiness.fixtures :as fx]
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [ai.miniforge.agent-environment-readiness.reasons :as reasons]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} triggers
  "One change to the ready evidence for each reason, in precedence order. The
   timeout drops the first check's result, so its step comes before the
   failed check's: step order alone does not decide."
  [[:reason/policy-refused #(assoc-in % [:evidence/observed :observed/refusals] ["pods \"api-0\" is forbidden"])]
   [:reason/image-architecture-mismatch
    #(assoc-in % [:evidence/observed :observed/workloads 1 :workload/pods 0 :pod/node-architecture] "s390x")]
   [:reason/job-failed #(assoc-in % [:evidence/observed :observed/jobs 0 :job/status] :job/failed)]
   [:reason/service-without-endpoints
    #(assoc-in % [:evidence/observed :observed/services 1 :service/ready-endpoints] #{})]
   [:reason/dependency-unready #(assoc-in % [:evidence/observed :observed/workloads 2 :workload/ready] 0)]
   [:reason/check-failed #(assoc-in % [:evidence/results 1 :result/status] 503)]
   [:reason/readiness-timeout #(update % :evidence/results (comp vec rest))]
   [:reason/command-failed #(assoc % :evidence/command-exit-code 1)]])

(defn- ^{:stratum 0} verdict [evidence] (readiness/classify fx/declaration evidence))

(defn- ^{:stratum 0} outcome [v] ((juxt :readiness/ready? :readiness/reason :readiness/exit-code) v))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-ready-evidence-is-ready
  (let [v (verdict fx/evidence)]
    (is (m/validate readiness/Verdict v))
    (is (= [true nil 0] (outcome v)))
    (is (every? #(= :outcome/applied (:step/outcome %)) (:readiness/steps v)))
    (is (= {:endpoint/service "api" :endpoint/dns (str "api." fx/namespace-name ".svc.cluster.local")
            :endpoint/port 3000 :environment/uid fx/environment-uid}
           (second (:readiness/endpoints v))))))

(deftest ^{:stratum 1} test-invalid-input-is-an-anomaly
  (is (= :anomalies.agent-environment-readiness/invalid-declaration
         (anomaly/subtype (readiness/classify {} fx/evidence))))
  (is (= :anomalies.agent-environment-readiness/invalid-evidence (anomaly/subtype (verdict {})))))

(deftest ^{:stratum 1} test-endpoints-use-the-observed-cluster-domain
  (let [v (verdict (assoc-in fx/evidence [:evidence/observed :observed/cluster-domain] "tenant-a.internal"))]
    (is (m/validate readiness/Verdict v))
    (is (= (str "api." fx/namespace-name ".svc.tenant-a.internal") (:endpoint/dns (second (:readiness/endpoints v)))))))

(deftest ^{:stratum 1} test-workloads-of-two-kinds-may-share-a-name
  (let [twin (assoc (get-in fx/evidence [:evidence/observed :observed/workloads 1]) :workload/kind "statefulset")
        v (verdict (update-in fx/evidence [:evidence/observed :observed/workloads] conj twin))
        names (map :step/name (:readiness/steps v))]
    (is (= #{:workload-ready/deployment.api :workload-ready/statefulset.api}
           (set (filter #{:workload-ready/deployment.api :workload-ready/statefulset.api} names))))
    (is (apply distinct? names))))

(deftest ^{:stratum 1} test-each-reason-decides-alone
  (doseq [[reason trigger] triggers
          :let [v (verdict (trigger fx/evidence))]]
    (is (m/validate readiness/Verdict v) (str reason))
    (is (= [false reason (reasons/exit-code reason)] (outcome v)) (str reason))
    (is (= [] (:readiness/endpoints v)) (str reason))))

(deftest ^{:stratum 1} test-the-first-reason-in-precedence-decides
  (doseq [i (range (count triggers))
          :let [v (verdict (reduce (fn [e [_ trigger]] (trigger e)) fx/evidence (drop i triggers)))]]
    (is (= (first (nth triggers i)) (:readiness/reason v)))
    (is (= (set (map first (drop i triggers))) (set (keep :step/reason (:readiness/steps v)))))))

;; As seen on a cluster: the migration rolled back, so the api has no schema, is not ready, and its
;; Service has no ready endpoint. Every other workload is ready.
(deftest ^{:stratum 1} test-a-failed-job-outranks-the-symptoms-it-causes
  (let [v (verdict (-> fx/evidence
                       (assoc-in [:evidence/observed :observed/jobs 0 :job/status] :job/failed)
                       (assoc-in [:evidence/observed :observed/workloads 1 :workload/ready] 0)
                       (assoc-in [:evidence/observed :observed/services 1 :service/ready-endpoints] #{})))]
    (is (= [false :reason/job-failed (reasons/exit-code :reason/job-failed)] (outcome v)))
    (is (= {:service-endpoints/api :reason/service-without-endpoints
            :workload-ready/deployment.api :reason/dependency-unready :job-succeeded/migrate :reason/job-failed}
           (into {} (for [s (:readiness/steps v) :when (:step/reason s)] [(:step/name s) (:step/reason s)]))))))

(deftest ^{:stratum 1} test-checks-pass-only-on-their-expectation
  (doseq [[i observation] [[2 {:result/connected? false}] [3 {:result/exit-code 1}] [4 {:result/timed-out? true}]
                           [0 {:result/exit-code 0}] [3 {:result/status 200}]
                           [3 {:result/timed-out? false :result/escaped? true}]]
          :let [result (assoc observation :result/check (get-in fx/evidence [:evidence/results i :result/check]))]]
    (is (= :reason/check-failed (:readiness/reason (verdict (assoc-in fx/evidence [:evidence/results i] result))))
        (str observation))))

(deftest ^{:stratum 1} test-command-exit-zero-never-means-ready
  (is (true? (:readiness/ready? (verdict (assoc fx/evidence :evidence/command-exit-code 0)))))
  (doseq [[reason trigger] (butlast triggers)]
    (is (false? (:readiness/ready? (verdict (assoc (trigger fx/evidence) :evidence/command-exit-code 0))))
        (str reason)))
  (is (= :reason/readiness-timeout
         (:readiness/reason (verdict (assoc fx/evidence :evidence/command-exit-code 0 :evidence/results []))))))

(deftest ^{:stratum 1} test-an-architecture-error-is-a-mismatch-without-architectures
  (let [error {:error/container "app" :error/source :source/log-tail}
        pod [:evidence/observed :observed/workloads 1 :workload/pods 0]
        errors-in #(assoc-in fx/evidence (conj pod :pod/architecture-errors) %)
        v (verdict (errors-in #{error}))]
    (is (= [false :reason/image-architecture-mismatch (reasons/exit-code :reason/image-architecture-mismatch)]
           (outcome v)))
    (is (= #{(str (get-in fx/evidence (conj pod :pod/name)) "/app log-tail")}
           (some #(when (:step/reason %) (:step/causes %)) (:readiness/steps v))))
    (is (:readiness/ready? (verdict (errors-in #{}))) "no errors reported is no mismatch")
    (is (= :reason/image-architecture-mismatch
           (:readiness/reason (verdict (errors-in #{(assoc error :error/container "1db")}))))
        "a container name is an RFC 1123 label, which may start with a digit")
    (testing "the text the error was found in is not evidence, under any key"
      (doseq [bad [(assoc error :error/text "exec /app: exec format error")
                   (assoc error :error/container "exec /app: exec format error") (assoc error :error/source :source/stderr)]]
        (is (anomaly/anomaly? (verdict (errors-in #{bad}))) (str bad))))))

(deftest ^{:stratum 1} test-a-job-pods-architecture-error-is-a-mismatch
  (let [pod (assoc (get-in fx/evidence [:evidence/observed :observed/workloads 1 :workload/pods 0])
                   :pod/architecture-errors #{{:error/container "migrate" :error/source :source/message}})
        v (verdict (assoc-in fx/evidence [:evidence/observed :observed/jobs 0 :job/pods] [pod]))]
    (is (= [false :reason/image-architecture-mismatch (reasons/exit-code :reason/image-architecture-mismatch)]
           (outcome v)))
    (is (= {:architecture/job.migrate #{(str (:pod/name pod) "/migrate message")}}
           (into {} (for [s (:readiness/steps v) :when (:step/reason s)] [(:step/name s) (:step/causes s)]))))
    (is (:readiness/ready? (verdict (assoc-in fx/evidence [:evidence/observed :observed/jobs 0 :job/pods] [])))
        "a Job's pods without errors leave it to its completion")
    (is (anomaly/anomaly? (verdict (assoc-in fx/evidence [:evidence/observed :observed/jobs 0 :job/pods]
                                             [(update pod :pod/architecture-errors conj
                                                      {:error/container "migrate" :error/source :source/message
                                                       :error/text "exec /app: exec format error"})])))
        "a Job pod's error text is no more evidence than a workload pod's")))

(deftest ^{:stratum 1} test-failed-steps-name-what-they-saw
  (testing "an unready workload's pod reasons"
    (let [v (verdict (-> fx/evidence
                         (assoc-in [:evidence/observed :observed/workloads 2 :workload/ready] 0)
                         (assoc-in [:evidence/observed :observed/workloads 2 :workload/pods 0 :pod/waiting-reasons]
                                   #{"CrashLoopBackOff"})))]
      (is (= {:step/name :workload-ready/deployment.queue-worker :step/outcome :outcome/failed
              :step/reason :reason/dependency-unready :step/causes #{"CrashLoopBackOff"}}
             (some #(when (= :workload-ready/deployment.queue-worker (:step/name %)) %) (:readiness/steps v))))))
  (testing "an unready workload's own causes, beside its pods' reasons"
    (let [v (verdict (-> fx/evidence
                         (assoc-in [:evidence/observed :observed/workloads 2 :workload/ready] 0)
                         (assoc-in [:evidence/observed :observed/workloads 2 :workload/causes] #{"revision-unknown"})
                         (assoc-in [:evidence/observed :observed/workloads 2 :workload/pods 0 :pod/waiting-reasons]
                                   #{"CrashLoopBackOff"})))]
      (is (= #{"revision-unknown" "CrashLoopBackOff"}
             (some #(when (= :workload-ready/deployment.queue-worker (:step/name %)) (:step/causes %))
                   (:readiness/steps v))))))
  (testing "a Job still running leaves a dependency unready"
    (is (= :reason/dependency-unready
           (:readiness/reason (verdict (assoc-in fx/evidence [:evidence/observed :observed/jobs 0 :job/status]
                                                 :job/running)))))))
