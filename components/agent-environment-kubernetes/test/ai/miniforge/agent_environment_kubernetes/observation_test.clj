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
(ns ai.miniforge.agent-environment-kubernetes.observation-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.objects :as objects]
   [ai.miniforge.agent-environment-kubernetes.observation :as observation]
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} state
  (observation/observed-state "cluster-1/ns-1" "mf-env-a" "cluster.local"
                              (observation/node-architectures "node-a\tarm64\nnode-b\t\n") {:items fx/namespace-items}))

(def ^{:stratum 0} command-declaration
  "A declaration of one command check, which the tests below pass."
  {:declaration/contract readiness/contract-version
   :declaration/timeout-seconds 60
   :declaration/checks [{:check/name :up
                         :check/kind :check/command
                         :check/timeout-seconds 5
                         :check/argv ["true"]
                         :check/expect-exit-code 0}]})

(def ^{:stratum 0} nothing-observed
  "Observed parts with nothing in them, for a verdict on a few chosen entries."
  {:observed/refusals []
   :observed/services []
   :observed/workloads []
   :observed/jobs []})

(defn- ^{:stratum 0} named
  "The entry among `entries` whose `name-key` is `entry-name`."
  [name-key entry-name entries]
  (some #(when (= entry-name (get % name-key)) %) entries))

(deftest ^{:stratum 0} test-a-check-pod-is-no-evidence
  (let [labelled {:miniforge.ai/readiness-check "true"}
        check-pod {:kind "Pod" :metadata {:name "check-1" :labels labelled} :status {:phase "Failed"}}
        other {:kind "Pod" :metadata {:name "app" :labels {:miniforge.ai/readiness-check "false"}} :status {:phase "Failed"}}
        db {:kind "StatefulSet" :metadata {:name "db" :uid "s1" :generation 1}
            :spec {:replicas 1} :status {:observedGeneration 1 :replicas 1 :updateRevision "r1"}}
        db-pod {:kind "Pod"
                :metadata {:name "db-0" :labels (assoc labelled :controller-revision-hash "r1")
                           :ownerReferences [{:kind "StatefulSet" :uid "s1" :controller true}]}
                :status {:conditions fx/ready-conditions}}
        read #(mapv (juxt :workload/name :workload/ready (comp (partial mapv :pod/name) :workload/pods))
                    (:observed/workloads (observation/observed-state "c/n" "mf-env-a" "cluster.local" {} {:items %})))]
    (testing "a pod labelled as a readiness check no controller owns → left out; one without that label → read"
      (is (= [["app" 0 ["app"]]] (read [check-pod other]))))
    (testing "the label on a pod a controller owns does not take it from its workload"
      (is (= [["db" 1 ["db-0"]]] (read [db db-pod]))))
    (let [by-namespace {:kind "Namespace"
                        :uid "n1"
                        :controller true}
          by-config-map {:kind "ConfigMap"
                         :uid "c1"}
          owned #(assoc-in %1 [:metadata :ownerReferences] [%2])]
      (testing "a Namespace as controller → the provider's own pod still read alone, its check pod still left out"
        (is (= [["app" 0 ["app"]]] (read [(owned check-pod by-namespace) (owned other by-namespace)]))))
      (testing "an owner not marked as controller → the pod still read alone"
        (is (= [["app" 0 ["app"]]] (read [(owned other by-config-map)])))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verdict-for
  "The verdict on `state` holding only the parts `held` gives, with the command check passed."
  [held]
  (let [observed (merge state nothing-observed held)]
    (readiness/classify command-declaration {:evidence/observed observed
                                             :evidence/results [{:result/check :up :result/exit-code 0}]
                                             :evidence/command-exit-code nil})))

(deftest ^{:stratum 1} test-a-namespace-list-reads-as-its-observed-state
  (is (m/validate readiness/ObservedState state))
  (is (= ["cluster-1/ns-1" "mf-env-a" "cluster.local"]
         ((juxt :observed/environment-uid :observed/namespace :observed/cluster-domain) state))))

(deftest ^{:stratum 1} test-workloads-count-only-ready-pods-at-the-current-revision
  (testing "controllers first, then each pod no controller names, a pod a Job controls in neither; a pod being
            deleted is never ready; a controller that has not seen its spec wants at least one pod"
    (is (= [["deployment" "api" 2 1] ["deployment" "web" 1 0] ["deployment" "shop" 1 1] ["statefulset" "db" 1 0]
            ["statefulset" "cache" 3 1] ["daemonset" "agent" 3 1] ["daemonset" "fresh" 1 0] ["daemonset" "edge" 1 0]
            ["pod" "unowned" 1 0] ["pod" "once" 1 1] ["pod" "debug" 1 1] ["pod" "leaving" 1 0] ["pod" "halted" 1 0]
            ["pod" "workload-ns-uid-1" 1 0] ["pod" "adopted" 1 1]]
           (mapv (juxt :workload/kind :workload/name :workload/desired :workload/ready) (:observed/workloads state)))))
  (testing "a workload's pods are its current, live ones: not an old revision's, not one being deleted, and not one
            whose reference does not name the workload controller"
    (is (= [["web-1-new"] ["shop-2-a"] ["cache-0"] []]
           (for [workload ["web" "shop" "cache" "leaving"]]
             (mapv :pod/name (:workload/pods (named :workload/name workload (:observed/workloads state))))))))
  (is (not (objects/matches? nil nil)) "an unknown revision matches no pod")
  (testing "a container that exited non-zero keeps the error in its last state"
    (let [halted (named :workload/name "halted" (:observed/workloads state))]
      (is (= [#{{:error/container "app" :error/source :source/message}}]
             (mapv :pod/architecture-errors (:workload/pods halted))))))
  (testing "a Deployment's pods through its current ReplicaSet, with reasons from every container and an exec format
            error, but none from the last state of a running container or an init container that has succeeded"
    (is (= [{:pod/name "api-1-a" :pod/node-architecture "arm64" :pod/images []
             :pod/waiting-reasons #{"CrashLoopBackOff"} :pod/terminated-reasons #{"Error"}
             :pod/architecture-errors #{{:error/container "api" :error/source :source/message}}}
            {:pod/name "api-1-b" :pod/node-architecture nil :pod/images []
             :pod/waiting-reasons #{} :pod/terminated-reasons #{"Completed" "OOMKilled" "Error"}}]
           (:workload/pods (first (:observed/workloads state))))))
  (is (not (str/includes? (pr-str state) "fixture-secret")) "no message text is kept"))

(deftest ^{:stratum 1} test-services-jobs-and-current-refusals
  (testing "a routed Service with its ready endpoints, an endpoint without a ready condition counted ready"
    (is (= [{:service/name "api" :service/ports #{80 9090} :service/ready-endpoints #{"192.0.2.1" "192.0.2.3"}}]
           (:observed/services state))))
  (is (= [["migrate" :job/failed] ["seed" :job/running] ["load" :job/succeeded] ["steady" :job/running]
          ["batch" :job/running] ["paused" :job/running] ["intake" :job/running] ["drain" :job/running]
          ["tally" :job/running]]
         (mapv (juxt :job/name :job/status) (:observed/jobs state))))
  (testing "each refusal once, only for a controller still listed and still short of pods: a Job short of its
            parallelism or of the completions it has left, without completions only until a pod succeeds, and not
            suspended"
    (is (= [fx/admission-refusal fx/quota-refusal fx/replica-refusal fx/surge-refusal fx/intake-refusal]
           (:observed/refusals state))))
  (testing "each Job with the pods it controls, a Job that succeeded with none"
    (is (= [["migrate-a"] [] [] ["steady-a"] [] [] [] [] []]
           (mapv #(mapv :pod/name (:job/pods %)) (:observed/jobs state))))))

(deftest ^{:stratum 1} test-an-architecture-error-decides-the-verdict-alone
  (let [declaration {:declaration/contract readiness/contract-version :declaration/timeout-seconds 60
                     :declaration/checks [{:check/name :api :check/kind :check/tcp :check/timeout-seconds 5
                                           :check/service "api" :check/port 80}]}
        only-api (assoc state :observed/refusals [] :observed/jobs [] :observed/workloads [(first (:observed/workloads state))])
        verdict (readiness/classify declaration {:evidence/observed only-api
                                                 :evidence/results [{:result/check :api :result/connected? true}]
                                                 :evidence/command-exit-code nil})]
    (is (= :reason/image-architecture-mismatch (:readiness/reason verdict)))
    (is (some #(= #{"api-1-a/api message"} (:step/causes %)) (:readiness/steps verdict)))
    (is (not (str/includes? (pr-str verdict) "exec format error")) "the verdict names the container, not the text")))

(deftest ^{:stratum 1} test-a-failed-service-container-keeps-the-environment-unready
  (let [own-pod (filterv #(= "workload-ns-uid-1" (:workload/name %)) (:observed/workloads state))
        observed (assoc state :observed/refusals [] :observed/jobs [] :observed/services [] :observed/workloads own-pod)
        verdict (readiness/classify command-declaration {:evidence/observed observed
                                                         :evidence/results [{:result/check :up :result/exit-code 0}]
                                                         :evidence/command-exit-code nil})
        failed (filter :step/reason (:readiness/steps verdict))]
    (is (= :reason/dependency-unready (:readiness/reason verdict)) "the workload container's check passes")
    (is (= [[:workload-ready/pod.workload-ns-uid-1 #{"Error"}]] (mapv (juxt :step/name :step/causes) failed)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-job-pods-architecture-error-decides-the-verdict
  (testing "a running Job's pod → the mismatch, not the running Job's dependency-unready"
    (let [verdict (verdict-for {:observed/jobs [(named :job/name "steady" (:observed/jobs state))]})
          steps (:readiness/steps verdict)
          failed (into {} (comp (filter :step/reason) (map (juxt :step/name :step/causes))) steps)]
      (is (= :reason/image-architecture-mismatch (:readiness/reason verdict)))
      (is (= {:architecture/job.steady #{"steady-a/app message"} :job-succeeded/steady #{}} failed))))
  (testing "a failed Job's pod → the mismatch, which explains the failure"
    (is (= :reason/image-architecture-mismatch
           (:readiness/reason (verdict-for {:observed/jobs [(named :job/name "migrate" (:observed/jobs state))]})))))
  (testing "a Job that succeeded on a retry after the error → ready"
    (is (:readiness/ready? (verdict-for {:observed/jobs [(named :job/name "load" (:observed/jobs state))]})))))

(deftest ^{:stratum 2} test-an-old-pods-error-does-not-fail-a-rollout-that-fixed-the-image
  (let [shop (named :workload/name "shop" (:observed/workloads state))]
    (is (:readiness/ready? (verdict-for {:observed/workloads [shop]}))
        "the old ReplicaSet's pod still crash-loops on exec format error; the new one is ready")))

(deftest ^{:stratum 2} test-a-daemonset-its-controller-has-not-seen-is-not-ready
  (let [verdict (verdict-for {:observed/workloads [(named :workload/name "fresh" (:observed/workloads state))]})]
    (is (= :reason/dependency-unready (:readiness/reason verdict)) "the command check passes")))

(deftest ^{:stratum 2} test-a-daemonset-without-its-template-generation-names-why-it-is-not-ready
  (let [stripped (map #(if (= "a1" (objects/uid-of %)) (update % :metadata dissoc :annotations) %) fx/namespace-items)
        observed (observation/observed-state "cluster-1/ns-1" "mf-env-a" "cluster.local" {} {:items stripped})
        agent (named :workload/name "agent" (:observed/workloads observed))
        verdict (verdict-for {:observed/workloads [agent]})]
    (is (= [0 [] #{observation/revision-unknown}] ((juxt :workload/ready :workload/pods :workload/causes) agent)))
    (is (= #{observation/revision-unknown}
           (some #(when (= :workload-ready/daemonset.agent (:step/name %)) (:step/causes %))
                 (:readiness/steps verdict))))
    (is (not-any? :workload/causes (:observed/workloads state)) "every workload whose revision can be read")))

(deftest ^{:stratum 2} test-a-refused-pod-behind-an-old-ready-daemonset-pod-is-policy-refused
  (let [verdict (verdict-for {:observed/workloads [(named :workload/name "edge" (:observed/workloads state))]
                              :observed/refusals (filterv #{fx/surge-refusal} (:observed/refusals state))})]
    (is (= :reason/policy-refused (:readiness/reason verdict)))))

(deftest ^{:stratum 2} test-a-work-queue-job-is-refused-only-until-a-pod-succeeds
  (testing "a work-queue Job with one of two pods active and none succeeded → its refusal decides the verdict"
    (let [intake (named :job/name "intake" (:observed/jobs state))
          verdict (verdict-for {:observed/jobs [intake]
                                :observed/refusals (filterv #{fx/intake-refusal} (:observed/refusals state))})]
      (is (= :reason/policy-refused (:readiness/reason verdict)))))
  (testing "the same Job after a pod succeeded makes no new pods, so its retained refusal is not policy-refused"
    (let [drain (named :job/name "drain" (:observed/jobs state))
          verdict (verdict-for {:observed/jobs [drain]
                                :observed/refusals (filterv #{fx/drain-refusal} (:observed/refusals state))})]
      (is (= :reason/dependency-unready (:readiness/reason verdict)))))
  (testing "a pod the controller has not yet moved into succeeded counts as succeeded → not policy-refused"
    (let [tally (named :job/name "tally" (:observed/jobs state))
          verdict (verdict-for {:observed/jobs [tally]
                                :observed/refusals (filterv #{fx/uncounted-refusal} (:observed/refusals state))})]
      (is (= :reason/dependency-unready (:readiness/reason verdict))))))
