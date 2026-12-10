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
(ns ai.miniforge.agent-environment-kubernetes.access-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.access :as access]
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} kata-tolerations
  "The class's own: one the settings name too, and one of its own."
  [fx/workload-pool-toleration {:key "katacontainers.io/kata" :operator "Equal" :value "" :effect "NoSchedule"}])

(def ^{:stratum 0} merged-tolerations "sandbox.example/pool|Equal|workloads|NoSchedule|\nkatacontainers.io/kata|Equal||NoSchedule|")

(def ^{:stratum 0} node-default-entries
  {"shared-kernel.runtime-class" "" "shared-kernel.node-selector" "" "shared-kernel.tolerations" ""})

(defn- ^{:stratum 0} pool-settings
  "The fixture settings with the dedicated kernel also tolerating the workload pool."
  []
  (assoc-in (fx/settings) [:kubernetes/runtimes :isolation/dedicated-kernel :runtime/tolerations] [fx/workload-pool-toleration]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-node-default-runtime-is-named-as-empty
  (let [settings (assoc (fx/settings) :kubernetes/runtimes (select-keys (:kubernetes/runtimes (fx/settings)) [:isolation/shared-kernel]))
        parameter (access/parameter settings {})]
    (is (= node-default-entries (:data parameter)) "every entry present, the runtime class empty, not missing")
    (is (= {:name "miniforge-agent-environment-provider-placement" :namespace "miniforge-agent-environment"}
           (select-keys (:metadata parameter) [:name :namespace])))))

(deftest ^{:stratum 1} test-a-runtime-class-scheduling-is-merged-as-the-api-server-merges-it
  (testing "given the class's own selector and tolerations → both selectors, each toleration once"
    (let [by-class {fx/kata {:nodeSelector {"katacontainers.io/kata-runtime" "true"} :tolerations kata-tolerations}}]
      (is (= (merge node-default-entries
                    {"dedicated-kernel.runtime-class" fx/kata
                     "dedicated-kernel.node-selector" "katacontainers.io/kata-runtime=true\nsandbox.example/kata=true"
                     "dedicated-kernel.tolerations" merged-tolerations})
             (:data (access/parameter (pool-settings) by-class))))))
  (testing "given a toleration bound in seconds → its seconds kept, so the policy refuses it"
    (is (= "k|Equal|v|NoSchedule|30"
           (get (access/level-data :isolation/shared-kernel {:runtime/node-selector {}}
                                   {:tolerations [{:key "k" :operator "Equal" :value "v" :effect "NoSchedule" :tolerationSeconds 30}]})
                "shared-kernel.tolerations"))))
  (testing "given a class not installed → the settings' placement alone"
    (is (= {"dedicated-kernel.runtime-class" fx/kata
            "dedicated-kernel.node-selector" "sandbox.example/kata=true"
            "dedicated-kernel.tolerations" "sandbox.example/pool|Equal|workloads|NoSchedule|"}
           (select-keys (:data (access/parameter (pool-settings) {}))
                        ["dedicated-kernel.runtime-class" "dedicated-kernel.node-selector" "dedicated-kernel.tolerations"])))))
