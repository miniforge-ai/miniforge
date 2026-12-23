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
(ns ai.miniforge.caller-identity.port-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.conformance-scenario :as s]
   [ai.miniforge.caller-identity.interface :as ci]
   [ai.miniforge.caller-identity.interface.protocol :as protocol]
   [ai.miniforge.tenancy.interface :as tenancy]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} invalid-output :anomalies.caller-identity/invalid-adapter-output)

(def ^{:stratum 0} failed :anomalies.caller-identity/adapter-failed)

(def ^{:stratum 0} material {:material/principal-id (s/id "alice")})

(defn ^{:stratum 0} authenticated
  "app-a's answer that it acts for `principal`, placed in `tenant`."
  [principal tenant]
  {:identity/caller "app-a"
   :identity/tenant (get-in s/scenario [:directory/tenants (s/id tenant)])
   :identity/principal (get-in s/scenario [:directory/members (s/id principal) :member/principal])})

(defn ^{:stratum 0} respond [answer]
  (if (instance? Throwable answer) (throw answer) answer))

(def ^{:stratum 0} decision
  {:decision/allowed? true :decision/reason :granted/own-run :decision/policy-revision "r1"})

(def ^{:stratum 0} revisions
  "A decision's policy revision, and whether the port lets it through."
  {"256 characters spanning ! to ~" [(apply str (take 256 (cycle (map char (range 0x21 0x7F))))) true]
   "a 64-character hex hash" [(apply str (repeat 8 "0123abcd")) true]
   "257 characters" [(apply str (repeat 257 "a")) false]
   "a space" ["bundle 2026.12" false]
   "a control character" ["etag\u0007" false]
   "a trailing newline" ["r1\n" false]
   "no characters" ["" false]})

(def ^{:stratum 0} run (s/run "alice" "tenant-a"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} stub
  "An adapter that answers every call with `answer`, or throws it when it is a Throwable."
  [answer]
  (reify
    protocol/Authenticator
    (authenticate [_ _] (respond answer))

    protocol/Authorizer
    (authorize [_ _ _ _] (respond answer))))

(def ^{:stratum 1} acting (tenancy/establish-acting (authenticated "alice" "tenant-a") s/now))

(def ^{:stratum 1} authentications
  "An adapter's answer, and what the port returns for it: :answer when it passes as is."
  {"a valid answer" [(authenticated "alice" "tenant-a") :answer]
   "an answer for another principal" [(authenticated "erin" "tenant-b") invalid-output]
   "a principal placed in another tenant" [(authenticated "alice" "tenant-b") invalid-output]
   "an answer without a caller" [(dissoc (authenticated "alice" "tenant-a") :identity/caller) invalid-output]
   "an answer that is a list" ['(:identity/caller "app-a" :identity/tenant) invalid-output]
   "an anomaly" [(anomaly/sub-anomaly :unauthorized :x/refused "refused" {}) :answer]
   "a thrown ex-info" [(ex-info "boom" {}) failed]
   "a thrown exception" [(RuntimeException. "boom") failed]})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-ports-refuse-bad-input-and-non-adapters
  (let [invalid :anomalies.caller-identity/invalid-input
        authorize (fn [answer action] (ci/authorize (stub answer) acting action run))]
    (is (= invalid (anomaly/subtype (ci/authenticate (stub (authenticated "alice" "tenant-a")) {}))))
    (is (= failed (anomaly/subtype (ci/authenticate {} material))))
    (is (= decision (authorize decision :run/read)))
    (is (= invalid (anomaly/subtype (authorize decision :job/delete))))
    (testing "a run with no workflow, a blank workflow id, or a workflow with another key is invalid input"
      (is (= [invalid invalid invalid]
             (map #(anomaly/subtype (ci/authorize (stub decision) acting :run/read %))
                  [(dissoc run :resource/workflow) (assoc-in run [:resource/workflow :workflow/id] " ")
                   (assoc-in run [:resource/workflow :workflow/any?] true)]))))
    (is (= invalid-output (anomaly/subtype (authorize (dissoc decision :decision/policy-revision) :run/read))))
    (is (= invalid-output (anomaly/subtype (ci/authorize (stub decision) acting :run/read
                                                         (assoc run :resource/tenant-id (s/id "tenant-b"))))))
    (is (= failed (anomaly/subtype (authorize (ex-info "boom" {}) :run/read))))))

(deftest ^{:stratum 2} test-a-decision-names-a-revision-the-job-api-can-carry
  (doseq [[label [revision passes?]] revisions]
    (testing (str "given a revision of " label " → " (if passes? "passed" "refused"))
      (let [answer (assoc decision :decision/policy-revision revision)
            result (ci/authorize (stub answer) acting :run/read run)]
        (is (= passes? (m/validate ci/PolicyRevision revision)))
        (is (= (if passes? answer invalid-output)
               (if (anomaly/anomaly? result) (anomaly/subtype result) result)))))))

(deftest ^{:stratum 2} test-authentication-output-is-checked-against-the-material
  (doseq [[label [answer expected]] authentications]
    (testing (str "given " label " → " expected)
      (let [result (ci/authenticate (stub answer) material)]
        (is (= expected (if (= answer result) :answer (anomaly/subtype result))))))))
