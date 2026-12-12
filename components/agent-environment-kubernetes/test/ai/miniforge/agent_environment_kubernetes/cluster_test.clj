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
(ns ai.miniforge.agent-environment-kubernetes.cluster-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} lost
  "A runner answer for a kubectl call that outlived its deadline."
  (anomaly/anomaly :timeout "kubectl deadline" {}))

(defn- ^{:stratum 0} pod-json
  "A Running pod whose Ready condition has `status`."
  [status]
  (json/generate-string {:status {:phase "Running" :conditions [{:type "Ready" :status status}]}}))

(defn- ^{:stratum 0} identity-given
  [answer]
  (cluster/namespace-identity (fx/scripted (atom []) [[["get" "namespace"] answer]]) fx/namespace-name))

(deftest ^{:stratum 0} test-placement-needs-a-node-match-by-default
  (let [calls (atom [])
        eligible? #(cluster/placement-available? (fx/scripted calls [[["get" "nodes"] %]])
                                                 {:runtime/node-selector fx/kata-nodes})]
    (is (true? (eligible? (fx/result 0 "node/sandbox-1"))))
    (is (false? (eligible? (fx/result 0 ""))))
    (is (false? (eligible? fx/unreachable)))
    (is (= ["get" "nodes" "-o" "name" "-l" "sandbox.example/kata=true"] (:args (first @calls))))))

(deftest ^{:stratum 0} test-the-api-endpoint-is-read-from-the-kubeconfig-alone
  (let [endpoint-given #(cluster/endpoint (fx/scripted (atom []) [[["config" "view"] %]]))]
    (testing "given the context's server → its URL"
      (is (= {:kubernetes/server fx/server} (endpoint-given (fx/result 0 (str fx/server "\n"))))))
    (testing "given a forwarded endpoint → its URL and the certificate hostname"
      (is (= {:kubernetes/server "https://127.0.0.1:9443"
              :kubernetes/tls-server-name "sandbox.example.invalid"}
             (endpoint-given (fx/result 0 "https://127.0.0.1:9443\nsandbox.example.invalid")))))
    (testing "given no server, or an unreadable kubeconfig → server-unresolved"
      (is (= :anomalies.agent-environment-kubernetes/server-unresolved (anomaly/subtype (endpoint-given (fx/result 0 "\nsandbox.example.invalid")))))
      (is (= :anomalies.agent-environment-kubernetes/server-unresolved (anomaly/subtype (endpoint-given fx/unreachable)))))))

(deftest ^{:stratum 0} test-a-runtime-class-scheduling-is-read-with-its-selector-keys-whole
  (let [scheduling-of #(cluster/runtime-class-scheduling (fx/scripted (atom []) [[["get" "runtimeclass"] %]]) fx/kata)
        scheduled {:scheduling {:nodeSelector {"katacontainers.io/kata-runtime" "true"}
                                :tolerations [{:key "pool" :operator "Exists" :effect "NoSchedule"}]}}]
    (testing "given a class with scheduling → its selector by string key and its tolerations"
      (is (= {:nodeSelector {"katacontainers.io/kata-runtime" "true"}
              :tolerations [{:key "pool" :operator "Exists" :effect "NoSchedule"}]}
             (scheduling-of (fx/result 0 (json/generate-string scheduled))))))
    (testing "given a class without scheduling → both empty; given no class → nil"
      (is (= {:nodeSelector {} :tolerations []} (scheduling-of (fx/result 0 (json/generate-string {:handler "runc"})))))
      (is (nil? (scheduling-of (fx/result 0 "")))))
    (testing "given a failed read → cluster-read-failed, never absence"
      (is (= :anomalies.agent-environment-kubernetes/cluster-read-failed (anomaly/subtype (scheduling-of fx/unreachable)))))))

(deftest ^{:stratum 0} test-only-json-is-parsed
  (testing "given a JSON object → it; a failed call → nil; any other output, or none → output-unparseable"
    (is (= {:kind "Pod"} (cluster/parsed (fx/result 0 "{\"kind\":\"Pod\"}"))))
    (is (nil? (cluster/parsed fx/unreachable)))
    (is (= (repeat 6 :anomalies.agent-environment-kubernetes/output-unparseable)
           (mapv #(anomaly/subtype (cluster/parsed (fx/result 0 %))) ["pod/x created" "" "null" "5" "\"x\"" "[{}]"])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-namespace-identity-is-absent-only-when-the-api-says-so
  (testing "given an existing namespace → the cluster's UID, the namespace's UID and labelled generation"
    (is (= {:cluster/uid fx/cluster-uid :namespace/uid fx/uid :namespace/generation fx/generation
            :namespace/isolation nil :namespace/profile nil}
           (identity-given (fx/unlabelled-read fx/uid)))))
  (testing "given an isolation label and a profile hash → read with the identity"
    (is (= {:namespace/isolation "dedicated-kernel" :namespace/profile fx/stale-profile}
           (select-keys (identity-given (fx/profiled-read fx/uid fx/stale-profile)) [:namespace/isolation :namespace/profile]))))
  (testing "given a read that listed only kube-system → the cluster's UID and an absent namespace, read in one call that ignores not-found"
    (let [calls (atom [])]
      (is (= {:cluster/uid fx/cluster-uid :namespace/uid nil :namespace/generation nil :namespace/isolation nil :namespace/profile nil}
             (cluster/namespace-identity (fx/scripted calls [[["get" "namespace"] fx/absent-read]]) fx/namespace-name)))
      (is (= ["get" "namespace" "kube-system" fx/namespace-name] (take 4 (:args (first @calls)))))
      (is (some #{"--ignore-not-found=true"} (:args (first @calls))))))
  (testing "given a successful read that lists no kube-system, or prints nothing → unreadable, never absent"
    (is (= :anomalies.agent-environment-kubernetes/cluster-read-failed
           (anomaly/subtype (identity-given (fx/result 0 (json/generate-string {:kind "List" :items []}))))))
    (is (= :anomalies.agent-environment-kubernetes/cluster-read-failed (anomaly/subtype (identity-given (fx/result 0 ""))))))
  (testing "given a failed read whose error text says NotFound, as a credential helper's might → unreadable, never absent"
    (is (= :anomalies.agent-environment-kubernetes/cluster-read-failed (anomaly/subtype (identity-given fx/not-found)))))
  (testing "given an unreachable API server → an anomaly, never absence"
    (is (= :anomalies.agent-environment-kubernetes/cluster-read-failed (anomaly/subtype (identity-given fx/unreachable))))
    (is (= lost (identity-given lost)))))

(deftest ^{:stratum 1} test-a-namespace-without-a-generation-label-has-none
  (is (nil? (:namespace/generation (identity-given (fx/result 0 (fx/listing fx/cluster-uid {:name fx/namespace-name :uid fx/uid})))))))

(deftest ^{:stratum 1} test-only-an-answered-refusal-counts-as-refused
  (testing "given the API server refusing → refused"
    (is (cluster/refused? (fx/refusal "AlreadyExists")))
    (is (cluster/refused? (fx/refusal "Forbidden")))
    (is (cluster/refused? fx/policy-refusal) "an admission policy's refusal"))
  (testing "given a lost answer, success or not-found → not refused"
    (is (not (cluster/refused? lost)))
    (is (not (cluster/refused? (fx/result 0 ""))))
    (is (not (cluster/refused? fx/not-found)))))

(deftest ^{:stratum 1} test-a-create-that-never-started-failed
  (testing "given a create refused before kubectl started → failed, nothing was sent"
    (is (= :outcome/failed (cluster/created-outcome fx/unsent))))
  (testing "given a create whose answer was lost → uncertain"
    (is (= :outcome/uncertain (cluster/created-outcome lost)))))

(deftest ^{:stratum 1} test-a-pod-is-ready-only-on-its-ready-condition
  (let [pod-state #(cluster/pod-state (fx/scripted (atom []) [[["get" "pod"] %]]) fx/namespace-name fx/pod)
        running (pod-json "False")
        ready (pod-json "True")]
    (testing "given a Running pod whose Ready condition is false → not ready"
      (is (false? (:pod/ready? (pod-state (fx/result 0 running))))))
    (testing "given Ready true → ready"
      (is (true? (:pod/ready? (pod-state (fx/result 0 ready))))))
    (testing "given a pod that cannot be read → not ready"
      (is (false? (:pod/ready? (pod-state fx/unreachable)))))
    (testing "given container statuses → each container's readiness by name; none for an unread pod"
      (is (= {"workload" true "db" false}
             (:pod/containers (pod-state (fx/result 0 (fx/pod-json "shared-kernel" nil "False" {"workload" true "db" false}))))))
      (is (= {} (:pod/containers (pod-state fx/unreachable)))))))
