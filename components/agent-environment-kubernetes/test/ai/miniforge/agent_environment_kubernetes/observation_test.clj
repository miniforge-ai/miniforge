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

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-namespace-list-reads-as-its-observed-state
  (is (m/validate readiness/ObservedState state))
  (is (= ["cluster-1/ns-1" "mf-env-a" "cluster.local"]
         ((juxt :observed/environment-uid :observed/namespace :observed/cluster-domain) state))))

(deftest ^{:stratum 1} test-workloads-count-only-ready-pods-at-the-current-revision
  (testing "controllers first, then each pod no controller names, a pod a Job controls in neither; a pod being
            deleted is never ready"
    (is (= [["deployment" "api" 2 1] ["deployment" "web" 1 0] ["statefulset" "db" 1 0] ["statefulset" "cache" 3 1]
            ["daemonset" "agent" 3 1] ["pod" "unowned" 1 0] ["pod" "once" 1 1] ["pod" "debug" 1 1] ["pod" "leaving" 1 0]
            ["pod" "workload-ns-uid-1" 1 0] ["pod" "adopted" 1 1]]
           (mapv (juxt :workload/kind :workload/name :workload/desired :workload/ready) (:observed/workloads state)))))
  (testing "a pod whose reference to a StatefulSet does not name it controller is not among its pods"
    (is (= ["cache-0" "cache-1"]
           (mapv :pod/name (some #(when (= "cache" (:workload/name %)) (:workload/pods %)) (:observed/workloads state))))))
  (is (not (objects/matches? nil nil)) "an unknown revision matches no pod")
  (testing "a Deployment's pods through its ReplicaSets, with reasons from every container and an exec format error,
            but none from a running container's last state"
    (is (= [{:pod/name "api-0-a" :pod/node-architecture nil :pod/images []
             :pod/waiting-reasons #{} :pod/terminated-reasons #{}}
            {:pod/name "api-1-a" :pod/node-architecture "arm64" :pod/images []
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
          ["batch" :job/running] ["paused" :job/running]]
         (mapv (juxt :job/name :job/status) (:observed/jobs state))))
  (testing "each refusal once, only for a controller still listed and still short of pods: a Job short of its
            parallelism or of the completions it has left, and not suspended"
    (is (= [fx/admission-refusal fx/quota-refusal fx/replica-refusal] (:observed/refusals state))))
  (testing "each Job with the pods it controls"
    (is (= [[] [] [] [#{{:error/container "job" :error/source :source/message}}] [] []]
           (mapv #(mapv :pod/architecture-errors (:job/pods %)) (:observed/jobs state))))))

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

(deftest ^{:stratum 1} test-a-job-pods-architecture-error-decides-the-verdict
  (let [running (filterv #(= "steady" (:job/name %)) (:observed/jobs state))
        observed (assoc state :observed/refusals [] :observed/services [] :observed/workloads [] :observed/jobs running)
        verdict (readiness/classify command-declaration {:evidence/observed observed
                                                         :evidence/results [{:result/check :up :result/exit-code 0}]
                                                         :evidence/command-exit-code nil})
        failed (into {} (comp (filter :step/reason) (map (juxt :step/name :step/causes))) (:readiness/steps verdict))]
    (is (= :reason/image-architecture-mismatch (:readiness/reason verdict)) "not the running Job's dependency-unready")
    (is (= {:architecture/job.steady #{"steady-a/job message"} :job-succeeded/steady #{}} failed))))
