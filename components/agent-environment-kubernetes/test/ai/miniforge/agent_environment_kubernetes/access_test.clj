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
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment-kubernetes.room :as room]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} kata-scheduling
  "The class's own scheduling: its selector, one toleration the settings name too, and one of its own."
  {:nodeSelector {"katacontainers.io/kata-runtime" "true"}
   :tolerations [fx/workload-pool-toleration {:key "katacontainers.io/kata" :operator "Equal" :value "" :effect "NoSchedule"}]})

(def ^{:stratum 0} merged-tolerations "sandbox.example/pool|Equal|workloads|NoSchedule|\nkatacontainers.io/kata|Equal||NoSchedule|")

(def ^{:stratum 0} node-default-entries
  {"shared-kernel.runtime-class" "" "shared-kernel.node-selector" "" "shared-kernel.tolerations" ""
   "room.max-lease-seconds" "14400"})

(def ^{:stratum 0} step-names
  [:step/server-version-checked :step/runtime-classes-read :step/placement-checked :step/policy-applied :step/parameter-applied
   :step/policy-found :step/policy-enforced :step/pod-access-backfilled :step/grant-applied])

(def ^{:stratum 0} conflicting-scheduling
  "A class whose own selector gives the settings' dedicated-kernel key another value."
  {:nodeSelector {"sandbox.example/kata" "false" "katacontainers.io/kata-runtime" "true"} :tolerations []})

(def ^{:stratum 0} managed-listing
  "What the managed-namespace read prints: one environment's namespace, and one being deleted."
  (json/generate-string {:kind "List"
                         :items [{:metadata {:name "mf-env-a"} :status {:phase "Active"}}
                                 {:metadata {:name "mf-env-b"} :status {:phase "Terminating"}}]}))

(defn- ^{:stratum 0} version-out
  "What `kubectl version -o json` prints for an API server of minor `minor`."
  [minor]
  (json/generate-string {:clientVersion {:major "1" :minor "35"} :serverVersion {:major "1" :minor minor}}))

(defn- ^{:stratum 0} outcomes [install] (mapv (juxt :step/name :step/outcome) (:install/steps install)))

(defn- ^{:stratum 0} pool-settings
  "The fixture settings with the dedicated kernel also tolerating the workload pool."
  []
  (assoc-in (fx/settings) [:kubernetes/runtimes :isolation/dedicated-kernel :runtime/tolerations] [fx/workload-pool-toleration]))

(deftest ^{:stratum 0} test-every-policy-in-the-manifest-is-listed-and-bound
  (let [documents (str/split (slurp (io/resource access/rbac-resource)) #"\n---\n")
        named (fn [kind] (set (keep #(when (re-find (re-pattern (str "(?m)^kind: " kind "$")) %)
                                       (second (re-find #"(?m)^  name: (\S+)$" %)))
                                    documents)))]
    (testing "each ValidatingAdmissionPolicy in provider-rbac.yaml is in `policies`, with a binding of its name"
      (is (= (set access/policies) (named "ValidatingAdmissionPolicy") (named "ValidatingAdmissionPolicyBinding")))
      (is (= 7 (count access/policies))))))

(deftest ^{:stratum 0} test-no-match-condition-reads-the-namespace
  (let [conditions (map second (re-seq #"(?s)\n  matchConditions:\n(.*?)\n  \w" (slurp (io/resource access/rbac-resource))))]
    (testing "the API server gives a match condition no namespaceObject, so one that reads it refuses all it judges"
      (is (seq conditions))
      (is (not-any? #(str/includes? % "namespaceObject") conditions)))))

(deftest ^{:stratum 0} test-the-pod-policy-admits-only-the-key-the-provider-mounts
  (let [policy (slurp (io/resource access/rbac-resource))
        lifetime (get-in room/projection [:projected :sources 0 :serviceAccountToken :expirationSeconds])]
    (testing "the policy requires exactly the projection's token lifetime, the API server's minimum"
      (is (= 600 lifetime))
      (is (str/includes? policy (str "serviceAccountToken.expirationSeconds == " lifetime " &&"))))
    (testing "the policy reads the longest lease from the entry the parameter writes"
      (is (= 2 (count (re-seq (re-pattern (str "'" access/max-lease-entry "'")) policy)))))
    (testing "keyed workloads must explicitly request zero termination grace"
      (is (str/includes? policy "!variables.keyed || (has(object.spec.terminationGracePeriodSeconds) && object.spec.terminationGracePeriodSeconds == 0)")))))

(defn- ^{:stratum 0} class-admitted
  "`run`, with a server-side dry run of a pod naming `fx/kata` refused as
   RuntimeClass admission refuses a pod whose class is not installed."
  [run]
  (fn [settings args stdin]
    (if (and (some #{"--dry-run=server"} args)
             (= fx/kata (get-in (json/parse-string stdin true) [:spec :runtimeClassName])))
      (fx/failed-with (str "pods \"check-probe\" is forbidden: pod rejected: RuntimeClass \"" fx/kata "\" not found"))
      (run settings args stdin))))

(defn- ^{:stratum 0} check-pod-classes
  "The RuntimeClass each check-pod probe in `calls` named, nil for the node default."
  [calls]
  (let [sent (keep #(when (some #{"--dry-run=server"} (:args %)) (json/parse-string (:stdin %) true)) calls)]
    (distinct (map #(get-in % [:spec :runtimeClassName]) (filter #(get-in % [:metadata :labels :miniforge.ai/readiness-check]) sent)))))

(deftest ^{:stratum 0} test-a-namespace-list-with-no-json-is-never-an-empty-list
  (testing "given the managed namespaces listed with no JSON → output-unparseable, never none"
    (is (= :anomalies.agent-environment-kubernetes/output-unparseable
           (anomaly/subtype (access/managed-namespaces (fx/scripted (atom []) [[["get" "namespaces"] (fx/result 0 "namespace/x")]])))))))

(deftest ^{:stratum 0} test-worker-policy-parameter-pins-each-destination
  (let [config {:gateway [{:ip "192.0.2.4" :port 8443}] :dns [{:ip "192.0.2.53" :port 53}]}
        settings (assoc (fx/settings) :kubernetes/worker-egress config)
        data (:data (access/parameter settings {}))]
    (is (= "192.0.2.4/32|TCP|8443\n192.0.2.53/32|TCP|53\n192.0.2.53/32|UDP|53" (get data "worker.egress")))
    (is (not= (get data "digest") (get-in (access/parameter (fx/settings) {}) [:data "digest"])))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} installed
  "What `install-access!` returns on a scripted cluster answering `answers` first, then healthily:
   the class read prints its scheduling as `kubectl get runtimeclass -o json` does, and each
   policy refuses what the enforcement check asks for, the pod policy reading the parameter applied or,
   given `:frozen`, a parameter with that digest; the runner passed through `:wrap`, and `:pause` the check's."
  ([calls answers] (installed calls answers {}))
  ([calls answers {:keys [frozen wrap pause] :or {wrap identity pause (constantly nil)}}]
   (let [class-json (json/generate-string {:metadata {:name fx/kata} :scheduling kata-scheduling})
         probe-namespace (json/generate-string {:metadata {:name "miniforge-agent-environment-probe-x1"}})
         healthy [[["config" "view"] (fx/result 0 fx/server)]
                  [["version"] (fx/result 0 (version-out "37"))]
                  [["get" "namespaces"] (fx/result 0 managed-listing)]
                  [["create" "-f" "-" "-o" "json"] (fx/result 0 probe-namespace)]
                  [["get" "runtimeclass"] (fx/result 0 class-json)]]]
     (kubernetes/install-access! (fx/settings) (wrap (fx/enforcing-runner calls (into answers healthy) frozen)) pause))))

(deftest ^{:stratum 1} test-the-node-default-runtime-is-named-as-empty
  (let [settings (assoc (fx/settings) :kubernetes/runtimes (select-keys (:kubernetes/runtimes (fx/settings)) [:isolation/shared-kernel]))
        parameter (access/parameter settings {})]
    (is (= node-default-entries (dissoc (:data parameter) "digest")) "every entry present, the runtime class empty, not missing")
    (is (= {:name "miniforge-agent-environment-provider-placement" :namespace "miniforge-agent-environment"}
           (select-keys (:metadata parameter) [:name :namespace])))))

(deftest ^{:stratum 1} test-a-runtime-class-scheduling-is-merged-as-the-api-server-merges-it
  (testing "given the class's own selector and tolerations → both selectors, each toleration once"
    (let [by-class {fx/kata kata-scheduling}]
      (is (= (merge node-default-entries
                    {"dedicated-kernel.runtime-class" fx/kata
                     "dedicated-kernel.node-selector" "katacontainers.io/kata-runtime=true\nsandbox.example/kata=true"
                     "dedicated-kernel.tolerations" merged-tolerations})
             (dissoc (:data (access/parameter (pool-settings) by-class)) "digest")))))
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

(deftest ^{:stratum 1} test-a-class-selector-conflicting-with-the-settings-is-found
  (testing "given a class giving a settings key another value → placement-conflict naming the level, the key and both values"
    (let [found (access/placement-conflict (fx/settings) {fx/kata conflicting-scheduling})]
      (is (= :anomalies.agent-environment-kubernetes/placement-conflict (anomaly/subtype found)))
      (is (= {:runtime/isolation :isolation/dedicated-kernel :runtime/class fx/kata
              :selector/key "sandbox.example/kata" :selector/value "true" :selector/class-value "false"}
             (:anomaly/data found)))
      (is (str/includes? (:anomaly/message found) "sandbox.example/kata=true"))))
  (testing "given a class adding its own keys, repeating a settings value, or not installed → no conflict"
    (is (nil? (access/placement-conflict (fx/settings) {fx/kata kata-scheduling})))
    (is (nil? (access/placement-conflict (fx/settings) {fx/kata {:nodeSelector fx/kata-nodes}})))
    (is (nil? (access/placement-conflict (fx/settings) {})))))

(deftest ^{:stratum 1} test-the-parameter-names-the-digest-of-its-placement
  (let [digest #(get-in (access/parameter % {}) [:data "digest"])]
    (testing "given the same placement → the same digest, a SHA-256 in hex"
      (is (re-matches #"[0-9a-f]{64}" (str (digest (pool-settings)))))
      (is (= (digest (pool-settings)) (digest (pool-settings)))))
    (testing "given another toleration → another digest"
      (is (not= (digest (pool-settings)) (digest (fx/settings)))))
    (testing "given a caller's printer bindings that truncate → the same digests, still distinct"
      (let [plain [(digest (pool-settings)) (digest (fx/settings))]]
        (binding [*print-length* 0 *print-level* 0]
          (is (= plain [(digest (pool-settings)) (digest (fx/settings))])))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-configured-class-not-installed-leaves-the-check-to-the-node-default
  (testing "given the dedicated kernel's RuntimeClass not installed → the check-pod probe on the node default, and the install completes"
    (let [calls (atom [])
          install (installed calls [[["get" "runtimeclass"] (fx/result 0 "")]] {:wrap class-admitted})]
      (is (= [:step/grant-applied :outcome/applied] (peek (outcomes install))))
      (is (= [nil] (check-pod-classes @calls)))))
  (testing "given it installed → the check-pod probe placed on it"
    (let [calls (atom [])]
      (installed calls [])
      (is (= [fx/kata] (check-pod-classes @calls))))))

(deftest ^{:stratum 2} test-the-install-applies-policy-then-parameter-then-grant
  (let [calls (atom [])
        install (installed calls [])
        writes (filterv #(#{"apply" "get"} (first (:args %))) @calls)
        manifest (slurp (io/resource access/rbac-resource))]
    (testing "given a healthy cluster → every step applied, in order"
      (is (= (mapv #(vector % :outcome/applied) step-names) (outcomes install)))
      (is (nil? (:install/failure install))))
    (testing "the policy step, the parameter derived from the settings and the class read, the lookup, the backfill, then the grant"
      (is (= [["get" "runtimeclass" fx/kata "-o" "json" "--ignore-not-found=true"]
              ["apply" "-f" "-" "-l" "miniforge.ai/install-step=policy"]
              ["apply" "-f" "-"]
              (into ["get" "-n" "miniforge-agent-environment" "-o" "name"] access/installed)
              ["get" "namespaces" "-l" "app.kubernetes.io/managed-by=miniforge-agent-environment,!miniforge.ai/install-probe" "-o" "json"]
              ["apply" "-n" "mf-env-a" "-f" "-"]
              ["apply" "-f" "-" "-l" "miniforge.ai/install-step=grant"]]
             (mapv :args writes)))
      (is (= [manifest nil nil manifest] (mapv :stdin (keep-indexed #(when (#{1 3 4 6} %1) %2) writes))))
      (is (= merged-tolerations (get-in (json/parse-string (:stdin (nth writes 2))) ["data" "dedicated-kernel.tolerations"]))))
    (testing "the backfill binds the pod access role to the provider in its namespace not being deleted"
      (is (= ["mf-env-a" "miniforge-agent-environment-provider-pods"
              [{:kind "ServiceAccount" :name "provider" :namespace "miniforge-agent-environment"}]]
             ((juxt (comp :namespace :metadata) (comp :name :roleRef) :subjects) (json/parse-string (:stdin (nth writes 5)) true)))))))

(deftest ^{:stratum 2} test-the-install-stops-at-the-first-failed-step
  (testing "given the lookup failing → no grant applied, and the failed call kept"
    (let [calls (atom [])
          install (installed calls [[["get" "-n"] fx/not-found]])]
      (is (= [:outcome/applied :outcome/applied :outcome/applied :outcome/applied :outcome/applied :outcome/failed]
             (mapv second (outcomes install))))
      (is (= fx/not-found (:install/failure install)))
      (is (not-any? #(= "miniforge.ai/install-step=grant" (last (:args %))) @calls))))
  (testing "given a request the policies never refuse → neither backfill nor grant applied"
    (let [calls (atom [])
          install (installed calls [[["create" "-f" "-" "--dry-run=server"] (fx/result 0 "namespace/x")]])]
      (is (= [:step/policy-enforced :outcome/failed] (peek (outcomes install))))
      (is (= :anomalies.agent-environment-kubernetes/policy-unenforced (anomaly/subtype (:install/failure install))))
      (is (not-any? #(#{["get" "namespaces"] ["apply" "-n"]} (vec (take 2 (:args %)))) @calls))
      (is (not-any? #(= "miniforge.ai/install-step=grant" (last (:args %))) @calls))))
  (testing "given an API server reading an older parameter → stopped at the check, naming the fix, no backfill or grant"
    (let [calls (atom [])
          install (installed calls [] {:frozen "digest-older"})]
      (is (= [:step/policy-enforced :outcome/failed] (peek (outcomes install))))
      (is (= :anomalies.agent-environment-kubernetes/policy-unenforced (anomaly/subtype (:install/failure install))))
      (is (str/includes? (:anomaly/message (:install/failure install)) "restart the API server"))
      (is (not-any? #(#{["get" "namespaces"] ["apply" "-n"]} (vec (take 2 (:args %)))) @calls))
      (is (not-any? #(= "miniforge.ai/install-step=grant" (last (:args %))) @calls))))
  (testing "given a namespace's pod access binding refused → no grant applied, and the refusal kept"
    (let [calls (atom [])
          install (installed calls [[["apply" "-n" "mf-env-a"] (fx/refusal "Forbidden")]])]
      (is (= [:step/pod-access-backfilled :outcome/failed] (peek (outcomes install))))
      (is (= (fx/refusal "Forbidden") (:install/failure install)))
      (is (not-any? #(= "miniforge.ai/install-step=grant" (last (:args %))) @calls))))
  (testing "given the provider's namespaces unreadable → no binding or grant applied"
    (let [calls (atom [])
          install (installed calls [[["get" "namespaces"] fx/unreachable]])]
      (is (= [:step/pod-access-backfilled :outcome/failed] (peek (outcomes install))))
      (is (= :anomalies.agent-environment-kubernetes/cluster-read-failed (anomaly/subtype (:install/failure install))))
      (is (= 2 (count (filter #(= "apply" (first (:args %))) @calls))) "the policy step and the parameter only")))
  (testing "given a RuntimeClass that cannot be read → nothing applied"
    (let [calls (atom [])
          install (installed calls [[["get" "runtimeclass"] fx/unreachable]])]
      (is (= [[:step/server-version-checked :outcome/applied] [:step/runtime-classes-read :outcome/failed]] (outcomes install)))
      (is (= :anomalies.agent-environment-kubernetes/cluster-read-failed (anomaly/subtype (:install/failure install))))
      (is (not-any? #(= "apply" (first (:args %))) @calls))))
  (testing "given a class selector conflicting with the settings → refused after the class read, nothing applied, checked or granted"
    (let [calls (atom [])
          class-json (json/generate-string {:metadata {:name fx/kata} :scheduling conflicting-scheduling})
          install (installed calls [[["get" "runtimeclass"] (fx/result 0 class-json)]])]
      (is (= [[:step/server-version-checked :outcome/applied] [:step/runtime-classes-read :outcome/applied]
              [:step/placement-checked :outcome/failed]]
             (outcomes install)))
      (is (= :anomalies.agent-environment-kubernetes/placement-conflict (anomaly/subtype (:install/failure install))))
      (is (= ["config" "version" "get"] (mapv (comp first :args) @calls)) "the endpoint, the version and the class read only")))
  (testing "given invalid settings → refused before any call"
    (is (= :anomalies.agent-environment-kubernetes/invalid-settings
           (anomaly/subtype (kubernetes/install-access! (kubernetes/default-settings) (fx/provider-runner (atom []) [])))))))

(deftest ^{:stratum 2} test-an-interrupted-check-stops-the-install-and-deletes-its-namespace
  (doseq [[given options] [["a dry run interrupted" {:wrap #(fx/interrupting % (fn [args] (some #{"--dry-run=server"} args)))}]
                           ["the pause between rounds interrupted" {:wrap #(fx/interrupting % (constantly false))
                                                                    :pause (fn [_] (throw (InterruptedException.)))}]]]
    (testing (str "given " given " → check-interrupted in the first round, the namespace deleted, the interrupt still set, no backfill or grant")
      (let [calls (atom [])
            [install interrupted?] (fx/with-interrupt #(installed calls [] options))]
        (is (= [:step/policy-enforced :outcome/failed] (peek (outcomes install))))
        (is (= :anomalies.agent-environment-kubernetes/check-interrupted (anomaly/subtype (:install/failure install))))
        (is (= 1 (get-in (:install/failure install) [:anomaly/data :probe/round])) "no round retried")
        (is (= ["delete" "namespace" "miniforge-agent-environment-probe-x1" "--wait=false"] (:args (peek @calls))))
        (is interrupted?)
        (is (not-any? #(#{["get" "namespaces"] ["apply" "-n"]} (vec (take 2 (:args %)))) @calls))
        (is (not-any? #(= "miniforge.ai/install-step=grant" (last (:args %))) @calls))))))

(deftest ^{:stratum 2} test-the-install-refuses-a-server-older-than-the-minimum
  (testing "given Kubernetes 1.29 → refused before any other call, naming the version found"
    (let [calls (atom [])
          install (installed calls [[["version"] (fx/result 0 (version-out "29"))]])]
      (is (= [[:step/server-version-checked :outcome/failed]] (outcomes install)))
      (is (= :anomalies.agent-environment-kubernetes/server-unsupported (anomaly/subtype (:install/failure install))))
      (is (= [1 29] (get-in (:install/failure install) [:anomaly/data :server/version])))
      (is (= ["config" "version"] (mapv (comp first :args) @calls)))))
  (testing "given a server whose version cannot be read → cluster-read-failed, nothing applied"
    (let [calls (atom [])
          install (installed calls [[["version"] fx/unreachable]])]
      (is (= :anomalies.agent-environment-kubernetes/cluster-read-failed (anomaly/subtype (:install/failure install))))
      (is (not-any? #(= "apply" (first (:args %))) @calls))))
  (testing "given a managed cluster's minor such as 30+ → accepted; no server version → nil"
    (is (= [1 30] (access/server-version (version-out "30+"))))
    (is (= :outcome/applied (get-in (installed (atom []) [[["version"] (fx/result 0 (version-out "30+"))]]) [:install/steps 0 :step/outcome])))
    (is (nil? (access/server-version (json/generate-string {:clientVersion {:major "1" :minor "35"}}))))))
