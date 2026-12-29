;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-management platform
;; Author: Christopher Lester
;; Line: christopher@miniforge.ai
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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-acquire-test
  "The model gateway of one OCI acquisition (N11-delta-2 §5.8.9), one
   function at a time: the refusals before anything exists, the env-config
   the gate checks, the record, the attach and the release result."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway :as gateway]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-acquire :as sut]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-fixtures :as fx]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-sidecar :as sidecar]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.launch :as launch]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as process]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.llm.interface :as llm]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} podman (descriptor/make-descriptor {:runtime-kind :podman}))

(def ^{:stratum 0} attempt "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0")

(def ^{:stratum 0} now
  "The clock `prepare` reads in these tests."
  1767000000000)

(deftest ^{:stratum 0} test-the-image-wait-is-the-acquisitions-timeout
  (testing "given an acquisition timeout → the image wait is that timeout"
    (is (= 5000 (sut/image-wait-ms {:acquisition-timeout-ms 5000}))))
  (testing "given a zero or absent timeout → a positive default, the same for both"
    (is (pos? (sut/image-wait-ms {:acquisition-timeout-ms 0})))
    (is (= (sut/image-wait-ms {}) (sut/image-wait-ms {:acquisition-timeout-ms nil})))))

(deftest ^{:stratum 0} test-the-release-result-keeps-the-capsules-outcome-and-the-gateways-evidence
  (let [capsule-ok  (result/ok {:released? true})
        capsule-err (result/err :release-failed "no")
        gw-ok       (result/ok {:released? true :evidence/model-gateway {:requests 1}})
        gw-err      (result/err :egress/gateway-release-failed "kept" {:evidence/model-gateway {:requests 1}})]
    (testing "given no gateway → the capsule's result as it is"
      (is (= capsule-ok (sut/merged-release capsule-ok nil))))
    (testing "given a released capsule → the gateway's evidence or its failure"
      (is (= {:released? true :evidence/model-gateway {:requests 1}} (:data (sut/merged-release capsule-ok gw-ok))))
      (is (= :egress/gateway-release-failed (fx/code (sut/merged-release capsule-ok gw-err)))))
    (testing "given a capsule failure → that failure, carrying the gateway's result"
      (is (= :release-failed (fx/code (sut/merged-release capsule-err gw-ok))))
      (is (= {:released? true :evidence/model-gateway {:requests 1}}
             (get-in (sut/merged-release capsule-err gw-ok) [:error :data :model-gateway])))
      (is (= :egress/gateway-release-failed
             (get-in (sut/merged-release capsule-err gw-err) [:error :data :model-gateway :code]))))
    (testing "given a capsule the runtime did not remove → its :released? false, kept with either gateway outcome"
      (let [kept (result/ok {:released? false})]
        (is (= {:released? false :evidence/model-gateway {:requests 1}} (:data (sut/merged-release kept gw-ok))))
        (is (= :egress/gateway-release-failed (fx/code (sut/merged-release kept gw-err))))
        (is (= {:released? false} (get-in (sut/merged-release kept gw-err) [:error :data :capsule])))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} prepare
  "`sut/prepare` with the fixture backends, at `now`."
  [gateways env-config process-env]
  (with-redefs [llm/backends fx/backends]
    (sut/prepare podman gateways (delay fx/qualified-facts) "c" attempt env-config process-env now)))

(deftest ^{:stratum 1} test-start-records-the-gateway-under-the-capsules-name
  (let [gateways (atom {})
        seen     (atom nil)]
    (with-redefs [sidecar/start! (fn [_ launch] (reset! seen launch) (result/ok {:sidecar "c-gateway"}))]
      (testing "given no launch → ok, and no sidecar starts"
        (is (= (result/ok nil) (sut/start! podman gateways nil 1000)))
        (is (nil? @seen)))
      (testing "given a launch → the sidecar starts with the image wait, recorded under the capsule's name"
        (is (:ok? (sut/start! podman gateways {:container-name "c"} 1000)))
        (is (= 1000 (:image-wait-ms @seen)))
        (is (= {"c" {:sidecar "c-gateway"}} @gateways))))
    (with-redefs [sidecar/start! (constantly (result/err :egress/gateway-start-failed "no"))]
      (testing "given a sidecar that does not start → its failure, and nothing recorded"
        (is (= :egress/gateway-start-failed (fx/code (sut/start! podman gateways {:container-name "d"} 1000))))
        (is (not (contains? @gateways "d")))))
    (let [left {:attempt attempt :sidecar "e-gateway"}]
      (with-redefs [sidecar/start! (constantly (assoc-in (result/err :egress/gateway-start-failed "no")
                                                         [:error :data :release-record] left))]
        (testing "given a start whose own removal failed → its failure, and the record it left kept under the name"
          (is (= :egress/gateway-start-failed (fx/code (sut/start! podman gateways {:container-name "e"} 1000))))
          (is (= left (get @gateways "e"))))
        (testing "given another acquisition's record under the name → that record stays"
          (swap! gateways assoc "f" {:attempt "other"})
          (sut/start! podman gateways {:container-name "f"} 1000)
          (is (= {:attempt "other"} (get @gateways "f")))))
      (with-redefs [sidecar/start! (fn [& _] (throw (doto (ex-info "interrupted" {})
                                                      (.addSuppressed (ex-info "no" {:release-record left})))))]
        (testing "given a start that throws with the record it left suppressed → the throw, and the record kept"
          (is (thrown-with-msg? clojure.lang.ExceptionInfo #"interrupted"
                                (sut/start! podman gateways {:container-name "g"} 1000)))
          (is (= left (get @gateways "g"))))))))

(deftest ^{:stratum 1} test-attach-joins-each-network-and-stops-at-the-first-failure
  (let [joined (atom [])]
    (with-redefs [network/connect! (fn [_ net c] (swap! joined conj [net c])
                                     (if (= net "bad") (result/err :egress/network-attach-failed "no") (result/ok {})))]
      (testing "given no record for this launch → ok, nothing to join"
        (is (= (result/ok nil) (sut/attach! podman nil "id"))))
      (testing "given this launch's record → the capsule's id joins each network in order, stopping at the first failure"
        (is (:ok? (sut/attach! podman {:capsule-attach ["c-net"]} "id")))
        (is (= :egress/network-attach-failed (fx/code (sut/attach! podman {:capsule-attach ["bad" "never"]} "id"))))
        (is (= [["c-net" "id"] ["bad" "id"]] @joined))))))

(deftest ^{:stratum 1} test-release-forgets-only-a-released-gateway
  (let [gateways (atom {"c" {:sidecar "c-gateway" :attempt attempt}})
        checked  (atom [])]
    (with-redefs [sidecar/check-unowned (fn [_d capsule names] (swap! checked conj [capsule names]) nil)]
      (testing "given another capsule's name or no record map → only the check for its gateway's names"
        (is (nil? (sut/release! podman gateways "other" nil)))
        (is (nil? (sut/release! podman nil "c" nil)))
        (is (= [["other" ["other-gateway" "other-net"]] ["c" ["c-gateway" "c-net"]]] @checked)))
      (testing "given a launch attempt with no record → nil, and no check"
        (is (nil? (sut/release! podman gateways "other" attempt)))
        (is (= 2 (count @checked)))))
    (with-redefs [sidecar/release! (constantly (result/err :egress/gateway-release-failed "no"))]
      (testing "given a release that fails → its failure, and the record kept so a later release can retry"
        (is (= :egress/gateway-release-failed (fx/code (sut/release! podman gateways "c" nil))))
        (is (contains? @gateways "c"))))
    (with-redefs [sidecar/release! (constantly (result/ok {:released? true}))]
      (testing "given another launch attempt → that launch's gateway stays"
        (is (nil? (sut/release! podman gateways "c" "another-attempt")))
        (is (contains? @gateways "c")))
      (testing "given the record's own attempt → released and forgotten"
        (is (:ok? (sut/release! podman gateways "c" attempt)))
        (is (empty? @gateways))))))

(deftest ^{:stratum 1} test-an-isolated-profile-needs-the-runtimes-qualified-facts
  (let [run (fn [facts env-config]
              (with-redefs [llm/backends fx/backends]
                (sut/prepare podman (atom {}) facts "c" attempt env-config {} now)))]
    (testing "given facts the registry's qualification accepts → a launch"
      (is (result/ok? (run (delay fx/qualified-facts) fx/governed))))
    (testing "given a rootless runtime → unqualified, naming the fact"
      (let [r (run (delay (assoc fx/qualified-facts :rootless "true")) fx/governed)]
        (is (= :egress/runtime-unqualified (fx/code r)))
        (is (= :rootless (get-in r [:error :data :fact])))))
    (testing "given an executor that keeps no facts, or facts that could not be read → unqualified as :info"
      (doseq [facts [nil (delay nil)]]
        (is (= :info (get-in (run facts fx/governed) [:error :data :fact])))))
    (testing "given an earlier refusal or a profile without an isolated network → the facts are never read"
      (let [facts (delay (throw (ex-info "read" {})))]
        (is (= :egress/credential-not-substitutable
               (fx/code (run facts (assoc fx/governed :model-gateway/backend :codex)))))
        (is (= :egress/capability-missing (fx/code (run facts (assoc fx/governed :network-profile :restricted)))))
        (is (= :egress/gateway-needs-network (fx/code (run facts (assoc fx/governed :network-profile :none)))))
        (is (not (realized? facts)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-launch-without-the-key-is-unchanged
  (testing "given env-config without :model-gateway/backend → the same env-config and no launch"
    (let [env-config (dissoc fx/governed :model-gateway/backend)]
      (is (= {:env-config env-config} (:data (prepare nil env-config {})))))))

(deftest ^{:stratum 2} test-refusals-name-their-cause
  (testing "given an executor that keeps no gateway records → unrecorded"
    (is (= :egress/gateway-unrecorded (fx/code (prepare nil fx/governed {})))))
  (testing "given a backend or credential the gateway cannot serve → not substitutable"
    (is (= :egress/credential-not-substitutable
           (fx/code (prepare (atom {}) (assoc fx/governed :model-gateway/backend :codex :agent-backend :codex) {}))))
    (is (= :egress/credential-not-substitutable
           (fx/code (prepare (atom {}) (dissoc fx/governed :env) {"CLAUDE_CODE_OAUTH_TOKEN" "FAKE-oauth"})))))
  (testing "given :model-gateway/backend set to nil or false → refused first, not a launch without a gateway"
    (doseq [v [nil false]]
      (is (= :egress/credential-not-substitutable
             (fx/code (prepare nil (assoc fx/governed :model-gateway/backend v) {}))))))
  (testing "given :restricted, :none or :full → each profile's own refusal"
    (is (= :egress/capability-missing (fx/code (prepare (atom {}) (assoc fx/governed :network-profile :restricted) {}))))
    (is (= :egress/gateway-needs-network (fx/code (prepare (atom {}) (assoc fx/governed :network-profile :none) {}))))
    (is (= :egress/profile-forbidden (fx/code (prepare (atom {}) (assoc fx/governed :network-profile :full) {})))))
  (testing "given :none and no credential → the profile's refusal, before the credential's (§5.8.9 step 1)"
    (is (= :egress/gateway-needs-network
           (fx/code (prepare (atom {}) (-> fx/governed (assoc :network-profile :none) (dissoc :env)) {})))))
  (testing "given a refused launch → its refusal carries no credential value"
    (is (not (fx/holds-value? (prepare (atom {}) (assoc fx/governed :network-profile :none) {}))))))

(deftest ^{:stratum 2} test-a-gateway-of-another-backend-than-the-agents-is-refused
  (let [mismatched (prepare (atom {}) (assoc fx/governed :agent-backend :codex) {})]
    (testing "given :agent-backend :codex and a :claude gateway → refused, naming both backends and no value"
      (is (= :egress/credential-not-substitutable (fx/code mismatched)))
      (is (= {:backend :claude :agent-backend :codex} (get-in mismatched [:error :data])))
      (is (every? #(str/includes? (get-in mismatched [:error :message]) %) [":claude" ":codex"]))
      (is (not (fx/holds-value? mismatched)))))
  (with-redefs [gateway/resolve-gateway (fn [& _] (throw (ex-info "the credential was resolved" {})))]
    (testing "given a mismatch and a credential that cannot be resolved → the mismatch, the credential never resolved"
      (is (= {:backend :claude :agent-backend :codex}
             (get-in (prepare (atom {}) (assoc fx/governed :agent-backend :codex) {}) [:error :data])))))
  (doseq [[configured ok?] [[:codex false] [:claude true]]]
    (with-redefs [config/load-merged-config (constantly {:llm {:backend configured}})]
      (testing (str "given no :agent-backend and a configured " configured " → the configured backend decides")
        (is (= ok? (:ok? (prepare (atom {}) (dissoc fx/governed :agent-backend) {}))))))))

(deftest ^{:stratum 2} test-the-env-config-names-the-agent-backend-prepare-checked
  (let [env-config (with-redefs [config/load-merged-config (constantly {:llm {:backend :claude}})]
                     (get-in (prepare (atom {}) (dissoc fx/governed :agent-backend) {}) [:data :env-config]))]
    (testing "given no :agent-backend and a configured :claude → the env-config names :claude"
      (is (= :claude (:agent-backend env-config))))
    (testing "given a config read after prepare that throws → the launch plan never reads it"
      (with-redefs [config/load-merged-config (fn [] (throw (ex-info "the config was read again" {})))]
        (is (= "sha256:abc" (:image-digest (launch/build-launch-plan "sha256:abc" env-config {}))))))))

(deftest ^{:stratum 2} test-a-backend-that-is-not-a-keyword-is-named-by-its-type
  (let [given "sk-ant-api03-FAKE-BACKEND-VALUE-notarealkey0notarealkey0"
        r     (prepare (atom {}) (assoc fx/governed :model-gateway/backend given) {})]
    (testing "given a credential-like string as the backend → refused, naming its type and never the value"
      (is (= :egress/credential-not-substitutable (fx/code r)))
      (is (= {:backend-type "java.lang.String"} (get-in r [:error :data])))
      (is (str/includes? (get-in r [:error :message]) "java.lang.String"))
      (is (not (str/includes? (pr-str r) given))))))

(deftest ^{:stratum 2} test-the-gate-sees-the-token-and-the-gateway-not-the-value
  (testing "given a governed launch → the plan names the gateway and the token, and no value"
    (let [{:keys [env-config] launch-data :launch} (:data (prepare (atom {}) fx/governed {"NO_PROXY" "corp.example"}))
          token (:token launch-data)
          plan  (launch/build-launch-plan "sha256:abc" env-config {})]
      (is (re-matches #"[A-Za-z0-9_-]{43}" token))
      (is (= {"KEEP" "kept"} (:env env-config)) "env-config's :env loses the served credential")
      (is (= "http://c-gateway:8790" (get-in plan [:env "ANTHROPIC_BASE_URL"])))
      (is (= token (get-in plan [:env "ANTHROPIC_AUTH_TOKEN"])))
      (is (not (contains? (:env plan) "ANTHROPIC_API_KEY")))
      (is (= "corp.example,c-gateway" (get-in plan [:env "NO_PROXY"])))
      (is (= ["CLAUDE_CODE_USE_BEDROCK" "CLAUDE_CODE_USE_VERTEX"] (:model-gateway/provider-env env-config)))
      (is (= {:attempt attempt :container-name "c"}
             (select-keys launch-data [:attempt :container-name])))
      (is (= (get-in fx/governed [:env "ANTHROPIC_API_KEY"]) ((get-in launch-data [:resolved :value])))
          "the value stays in the resolved closure")
      (is (not (fx/holds-value? env-config)))
      (is (not (fx/holds-value? plan))))))

(deftest ^{:stratum 2} test-the-launch-holds-the-sidecars-lifetime
  (let [added (+ gateway/default-drain-ms process/default-release-timeout-ms)
        bound (fn [env-config] (get-in (prepare (atom {}) env-config {}) [:data :launch :lifetime-ms]))
        none  (dissoc fx/governed :time-limit-ms)]
    (testing "given a 10-minute :time-limit-ms → that limit plus the drain time plus the release's bound"
      (is (= (+ 600000 added) (bound fx/governed))))
    (testing "given only a deadline 60 s after the clock → the time left before it"
      (is (= (+ 60000 added) (bound (assoc none :deadline-ms (+ now 60000))))))
    (testing "given only a task timeout of 30 s → that timeout"
      (is (= (+ 30000 added) (bound (assoc none :resources {:resources/timeout-seconds 30})))))
    (testing "given all three → the soonest, as the capsule's time limit takes"
      (is (= (+ 30000 added) (bound (assoc fx/governed :deadline-ms (+ now 60000)
                                           :resources {:resources/timeout-seconds 30})))))))

(deftest ^{:stratum 2} test-a-launch-without-a-usable-time-limit-is-refused
  (testing "given no deadline, :time-limit-ms or task timeout, or a nil :time-limit-ms → :egress/gateway-unbounded naming the backend"
    (doseq [env-config [(dissoc fx/governed :time-limit-ms) (assoc fx/governed :time-limit-ms nil)]]
      (let [r (prepare (atom {}) env-config {})]
        (is (= :egress/gateway-unbounded (fx/code r)))
        (is (= {:backend :claude} (get-in r [:error :data])))
        (is (str/includes? (get-in r [:error :message]) ":claude"))
        (is (nil? (:data r))))))
  (testing "given a limit that is not a whole number or gives no positive lifetime → :egress/gateway-unbounded naming the limit"
    (doseq [v [1.5 "600000" -10000000]]
      (let [r (prepare (atom {}) (assoc fx/governed :time-limit-ms v) {})]
        (is (= :egress/gateway-unbounded (fx/code r)) (pr-str v))
        (is (= {:backend :claude :time-limit-ms v} (get-in r [:error :data])) (pr-str v))))))

(deftest ^{:stratum 2} test-each-acquisition-gets-its-own-token
  (testing "given two acquisitions of the same launch → two different tokens"
    (is (not= (get-in (prepare (atom {}) fx/governed {}) [:data :launch :token])
              (get-in (prepare (atom {}) fx/governed {}) [:data :launch :token])))))
