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
(ns ai.miniforge.agent-environment-kubernetes.readiness-port-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.observation :as observation]
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} lost
  "The boundary's answer for a call that outlived its deadline."
  (anomaly/sub-anomaly :timeout :anomalies.agent-environment-kubernetes/kubectl-timeout "kubectl deadline" {}))

(def ^{:stratum 0} answers
  "A healthy cluster: the namespace, a DaemonSet and its pod listed in it, one node, and a command that exits 0."
  [[["config" "view"] (fx/result 0 fx/server)]
   [["get" "namespace"] (fx/namespace-read fx/uid)]
   [["get" observation/listed-kinds]
    (fx/result 0 (json/generate-string {:kind "List" :items [{:kind "DaemonSet" :metadata {:name "agent" :uid "a1" :generation 1
                                                                                           :annotations {:deprecated.daemonset.template.generation "1"}}
                                                              :status {:observedGeneration 1 :desiredNumberScheduled 1 :currentNumberScheduled 1
                                                                       :numberReady 1 :updatedNumberScheduled 1}}
                                                             {:kind "Pod" :metadata {:name "agent-0" :labels {:pod-template-generation "1"}
                                                                                     :ownerReferences [{:kind "DaemonSet" :uid "a1" :controller true}]}
                                                              :spec {:nodeName "node-a"} :status {:conditions fx/ready-conditions}}]}))]
   [["get" "nodes"] (fx/result 0 "node-a\tarm64\n")]
   [["exec"] (fx/result 0 "")]])

(def ^{:stratum 0} ample-ms "A budget no scripted call comes near: the scripted answers alone decide." 60000)

(def ^{:stratum 0} command-check
  {:check/name :ok :check/kind :check/command :check/timeout-seconds 1 :check/argv ["true"] :check/expect-exit-code 0})

(def ^{:stratum 0} http-check
  {:check/name :web :check/kind :check/http :check/timeout-seconds 5 :check/service "web" :check/port 80
   :check/path "/" :check/expect-status 200})

(def ^{:stratum 0} answered-200
  "A read of an HTTP check's pod whose probe wrote status 200."
  (fx/result 0 (json/generate-string {:status {:containerStatuses [{:name manifests/check-container-name
                                                                    :state {:terminated {:exitCode 0 :message "200"}}}]}})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} provider [calls overrides]
  (kubernetes/create-provider (fx/settings) (fx/provider-runner calls (into (vec overrides) answers))))

(defn- ^{:stratum 1} checked
  "Run `check` with `timeout-ms` on a provider over `overrides`: its result and every exec it made."
  [check timeout-ms overrides]
  (let [calls (atom [])
        p (kubernetes/create-provider (fx/settings) (fx/provider-runner calls (into (vec overrides) answers)))]
    [(protocol/run-check! p fx/target check timeout-ms) (filterv #(= "exec" (first (:args %))) @calls)]))

(deftest ^{:stratum 1} test-an-http-check-pod-is-placed-as-its-namespace-records
  (let [calls (atom [])
        timeouts (atom #{})
        {:kubernetes/keys [check-grace-ms check-start-ms]} (fx/settings)
        run (fx/provider-runner calls (into [[["get" "service"] (fx/result 0 (str "ClusterIP/" fx/service-ip))]
                                             [["create"] (fx/result 0 (json/generate-string {:kind "Pod"}))]
                                             [["get" "pod"] answered-200]]
                                            answers))
        recording (fn [settings args stdin]
                    (when-not (= cluster/endpoint-query args)
                      (swap! timeouts conj (:kubernetes/command-timeout-ms settings)))
                    (run settings args stdin))
        result (protocol/run-check! (kubernetes/create-provider (fx/settings) recording) fx/target http-check ample-ms)
        manifest (json/parse-string (:stdin (first (filter #(= "create" (first (:args %))) @calls))) true)]
    (is (= {:result/check :web :result/status 200} result))
    (is (= ["dedicated-kernel" fx/kata] [(get-in manifest [:metadata :labels :miniforge.ai/isolation])
                                         (get-in manifest [:spec :runtimeClassName])]))
    (testing "every call after the endpoint read has the check's timeout, the grace and the time its pod has to start"
      (is (= #{(+ ample-ms check-grace-ms check-start-ms)} @timeouts)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-observe-state-reads-the-namespace-and-its-nodes
  (let [state (protocol/observe-state (provider (atom []) []) fx/target ample-ms)]
    (is (m/validate readiness/ObservedState state))
    (is (= [(:target/uid fx/target) fx/namespace-name "cluster.local" [["daemonset" "agent" 1 1 ["arm64"]]]]
           [(:observed/environment-uid state) (:observed/namespace state) (:observed/cluster-domain state)
            (mapv (juxt :workload/kind :workload/name :workload/desired :workload/ready
                        #(mapv :pod/node-architecture (:workload/pods %)))
                  (:observed/workloads state))])))
  (testing "given the namespace's objects listed with no JSON → output-unparseable, never an empty namespace"
    (is (= :anomalies.agent-environment-kubernetes/output-unparseable
           (anomaly/subtype (protocol/observe-state (provider (atom []) [[["get" observation/listed-kinds] (fx/result 0 "pod/x")]])
                                                    fx/target ample-ms))))))

(deftest ^{:stratum 2} test-observe-state-ends-at-its-budget-and-on-an-interrupt
  (testing "a read that failed once the budget passed → observe-timeout; before it → the read's own anomaly"
    (is (= :anomalies.agent-environment/observe-timeout
           (anomaly/subtype (protocol/observe-state (provider (atom []) [[["get" observation/listed-kinds] lost]]) fx/target 0))))
    (is (= :anomalies.agent-environment/observe-timeout (anomaly/subtype (protocol/observe-state (provider (atom []) []) fx/target 0)))
        "every read succeeded, but the state was built past the budget")
    (is (= :anomalies.agent-environment-kubernetes/kubectl-timeout
           (anomaly/subtype (protocol/observe-state (provider (atom []) [[["get" observation/listed-kinds] lost]]) fx/target ample-ms)))))
  (testing "an interrupt during the read → observe-interrupted, the flag left set"
    (let [runner (fx/interrupting (fx/provider-runner (atom []) answers) #(= observation/listed-kinds (second %)))
          [answer flag] (fx/with-interrupt #(protocol/observe-state (kubernetes/create-provider (fx/settings) runner) fx/target ample-ms))]
      (is (= [:anomalies.agent-environment/observe-interrupted true] [(anomaly/subtype answer) flag])))))

(deftest ^{:stratum 2} test-a-malformed-target-is-refused-before-any-read
  (doseq [target [(update fx/target :target/namespace keyword) (dissoc fx/target :target/namespace)]]
    (let [calls (atom [])
          p (provider calls [])]
      (is (= [:anomalies.agent-environment-kubernetes/target-missing :anomalies.agent-environment-kubernetes/target-missing]
             (mapv anomaly/subtype [(protocol/observe-state p target ample-ms) (protocol/run-check! p target command-check ample-ms)])))
      (is (not-any? #(= ["get" "namespace"] (take 2 (:args %))) @calls)))))

(deftest ^{:stratum 2} test-a-check-runs-in-the-workload-container-and-ends-on-an-interrupt
  (let [[result [exec]] (checked command-check ample-ms [])]
    (is (= {:result/check :ok :result/exit-code 0} result))
    (is (= ["exec" "-i" "-n" fx/namespace-name fx/pod] (take 5 (:args exec)))))
  (testing "an interrupt during the exec → check-interrupted, marked, the flag left set"
    (let [runner (fx/interrupting (fx/provider-runner (atom []) answers) #(= "exec" (first %)))
          [answer flag] (fx/with-interrupt #(protocol/run-check! (kubernetes/create-provider (fx/settings) runner)
                                                                 fx/target command-check ample-ms))]
      (is (= [:anomalies.agent-environment/check-interrupted true true]
             [(anomaly/subtype answer) (get-in answer [:anomaly/data :call/may-still-run?]) flag])))))

(deftest ^{:stratum 2} test-a-check-needs-the-current-profile-and-a-read-does-not
  (let [p (provider (atom []) [[["get" "namespace"] (fx/profiled-read fx/uid fx/stale-profile)]])]
    (is (= :anomalies.agent-environment-kubernetes/profile-changed
           (anomaly/subtype (protocol/run-check! p fx/target command-check ample-ms))))
    (is (m/validate readiness/ObservedState (protocol/observe-state p fx/target ample-ms)))))
