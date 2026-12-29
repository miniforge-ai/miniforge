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
(ns ai.miniforge.caller-identity.signed-test
  "The signed reference adapter accepts a request its caller signed for exactly what the
   server received, at a time within the skew, and then answers as the reference
   adapter does. Every refusal is free of keys and signatures."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.conformance-scenario :as s]
   [ai.miniforge.caller-identity.interface :as ci]
   [ai.miniforge.caller-identity.reference.request :as request]
   [ai.miniforge.caller-identity.reference.signing-config :as signing-config]
   [ai.miniforge.caller-identity.signed-fixtures :as f]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private shipped-skew-seconds
  "The skew `config/caller-identity/signed-requests.edn` ships, so a request signed this
   far from the clock is the furthest accepted."
  300)

(def ^{:stratum 0} ^:private adapter
  (ci/signed-reference-adapter f/directory {:now (constantly f/t0)}))

(defn- ^{:stratum 0} leaks?
  "True when `value` printed holds any 16 characters in a row of a signing key, in either
   case, or of `signature`."
  [value signature]
  (let [text (str/lower-case (pr-str value))]
    (boolean (some (fn [secret] (some #(str/includes? text (subs secret % (+ % 16))) (range (- (count secret) 15))))
                   (cond-> (vec (vals f/signing-keys)) signature (conj signature))))))

(defn- ^{:stratum 0} tampered
  "Alice's signed submit, then `change` applied to what the server received."
  [change]
  (update (f/as "app-a" "alice") :material/request change))

(deftest ^{:stratum 0} test-the-adapter-conforms
  (testing "given the conformance scenario with a key per caller → every check passes"
    (let [harness {:build #(ci/signed-reference-adapter (assoc % :directory/signing-keys f/signing-keys)
                                                        {:now (constantly f/t0)})
                   :material (fn [caller-id principal-id] (f/signed (f/unsigned caller-id principal-id)))}]
      (is (empty? (remove :check/passed? (ci/check-adapter harness)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} login
  [material]
  (ci/authenticate adapter material))

(deftest ^{:stratum 1} test-a-directory-needs-a-key-per-caller
  (testing "given a keyless caller, a key for no caller, a shared or malformed key → invalid-directory, no key"
    (let [secret-id (get f/signing-keys "app-a")
          secret-caller (assoc-in f/directory [:directory/callers secret-id] #{})]
      (doseq [[directory problem] [[secret-caller :caller/no-signing-key]
                                   [(assoc-in f/directory [:directory/signing-keys "app-z"] (get f/signing-keys "app-a"))
                                    :signing-key/undefined-callers]
                                   [(assoc-in f/directory [:directory/signing-keys (get f/signing-keys "app-a")]
                                              (apply str (repeat 64 "1")))
                                    :signing-key/undefined-callers]
                                   [(assoc-in secret-caller [:directory/signing-keys secret-id] secret-id)
                                    :signing-key/shared]
                                   [(assoc-in f/directory [:directory/signing-keys "app-b"]
                                              (str (get f/signing-keys "app-a") "00"))
                                    :directory/signing-keys]
                                   [(assoc-in f/directory [:directory/signing-keys (get f/signing-keys "app-a")]
                                              (get f/signing-keys "app-a"))
                                    :signing-key/undefined-callers]
                                   [(assoc-in secret-caller [:directory/signing-keys secret-id] request/zero-key)
                                    :signing-key/zero]
                                   [(assoc-in f/directory [:directory/callers (get f/signing-keys "app-a")] #{"erin"})
                                    :directory/callers]
                                   [(assoc f/directory (get f/signing-keys "app-a") 1) :directory/entry]
                                   [(assoc f/directory (keyword (get f/signing-keys "app-a")) 1) :directory/entry]
                                   [(update-in f/directory [:directory/signing-keys "app-a"] str/upper-case)
                                    :directory/signing-keys]
                                   [(update-in f/directory [:directory/signing-keys "app-a"] subs 2)
                                    :directory/signing-keys]
                                   [(assoc f/directory :directory/signing-keys (zipmap (vals f/signing-keys)
                                                                                       (keys f/signing-keys)))
                                    :directory/signing-keys]]]
        (let [refusal (ci/signed-reference-adapter directory)]
          (is (= :anomalies.caller-identity/invalid-directory (anomaly/subtype refusal)))
          (is (contains? (get-in refusal [:anomaly/data :problems]) problem) (pr-str refusal))
          (is (not (leaks? refusal nil))))))))

(deftest ^{:stratum 1} test-a-delegation-refusal-does-not-echo-a-signing-key
  (testing "given a correctly signed request from a caller named after another caller's key → a secret-free refusal"
    (let [caller-id (get f/signing-keys "app-a")
          caller-key (apply str (repeat 64 "1"))
          directory (-> f/directory
                        (assoc-in [:directory/callers caller-id] #{})
                        (assoc-in [:directory/signing-keys caller-id] caller-key))
          adapter (ci/signed-reference-adapter directory {:now (constantly f/t0)})
          material (f/signed (f/unsigned caller-id (s/id "alice")) caller-key)
          answer (ci/authenticate adapter material)]
      (is (= [:anomalies.caller-identity/not-delegated {}] [(anomaly/subtype answer) (:anomaly/data answer)]))
      (is (not (leaks? answer (:material/signature material)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-signed-request-authenticates
  (testing "given alice's submit signed by app-a → app-a acting for alice in tenant-a"
    (let [answer (login (f/as "app-a" "alice"))]
      (is (= ["app-a" (s/id "alice") (s/id "tenant-a")]
             [(:identity/caller answer) (get-in answer [:identity/principal :principal/id])
              (get-in answer [:identity/tenant :tenant/id])]))))
  (testing "given a read with no headers and no body → signed and accepted alike"
    (let [read (f/received :request/method "GET" :request/target "/v1/workflows"
                           :request/body-sha256 (f/sha256-hex ""))]
      (is (not (anomaly/anomaly? (login (f/as "app-a" "bob" :request (dissoc read :request/idempotency-key
                                                                             :request/content-type))))))))
  (testing "given a principal app-a may not act for → the reference adapter's refusal"
    (is (= :anomalies.caller-identity/not-delegated (anomaly/subtype (login (f/as "app-a" "erin")))))))

(deftest ^{:stratum 2} test-any-change-to-a-signed-request-is-refused
  (testing "given a signed request, then any covered field changed → bad-signature"
    (doseq [change [#(assoc % :request/method "PUT")
                    #(assoc % :request/target "/v1/jobs?trace=2")
                    #(assoc % :request/target "/v1/jobs")
                    #(assoc % :request/idempotency-key "key-2")
                    #(assoc % :request/idempotency-key "")
                    #(dissoc % :request/idempotency-key)
                    #(assoc % :request/content-type "text/plain")
                    #(dissoc % :request/content-type)
                    #(assoc % :request/body-sha256 (f/sha256-hex "{\"x\":1}"))]]
      (is (= :anomalies.caller-identity/bad-signature (anomaly/subtype (login (tampered change)))))))
  (testing "given the timestamp, caller or principal changed, or another caller's key → bad-signature"
    (let [sent (f/as "app-a" "alice")]
      (doseq [material [(assoc sent :material/timestamp (f/at-offset 1))
                        (assoc sent :material/principal-id (s/id "bob"))
                        (assoc sent :material/caller-id "app-b")
                        (f/signed (f/unsigned "app-a" (s/id "alice")) (get f/signing-keys "app-b"))]]
        (is (= :anomalies.caller-identity/bad-signature (anomaly/subtype (login material))))))))

(deftest ^{:stratum 2} test-the-timestamp-must-be-within-the-skew
  (testing "given a request signed the shipped skew before or after the clock → accepted; a second more → stale"
    (doseq [offset [(- shipped-skew-seconds) shipped-skew-seconds]]
      (is (not (anomaly/anomaly? (login (f/as "app-a" "alice" :timestamp (f/at-offset offset)))))))
    (doseq [offset [(- (inc shipped-skew-seconds)) (inc shipped-skew-seconds)]]
      (is (= :anomalies.caller-identity/stale-request
             (anomaly/subtype (login (f/as "app-a" "alice" :timestamp (f/at-offset offset))))))))
  (testing "given a config allowing 10 s → 10 s off is accepted, 11 s is stale"
    (let [narrow (with-redefs [signing-config/settings (constantly {:max-skew-seconds 10})]
                   (ci/signed-reference-adapter f/directory {:now (constantly f/t0)}))
          at #(ci/authenticate narrow (f/as "app-a" "alice" :timestamp (f/at-offset %)))]
      (is (not (anomaly/anomaly? (at 10))))
      (is (= :anomalies.caller-identity/stale-request (anomaly/subtype (at 11))))))
  (testing "given a bad signature on a stale timestamp → bad-signature, so a client learns nothing of the clock"
    (is (= :anomalies.caller-identity/bad-signature
           (anomaly/subtype (login (assoc (f/as "app-a" "alice" :timestamp (f/at-offset 3600))
                                          :material/signature (apply str (repeat 64 "0"))))))))
  (testing "given no clock → the system's, so a request signed at the fixtures' past time is stale"
    (is (= :anomalies.caller-identity/stale-request
           (anomaly/subtype (ci/authenticate (ci/signed-reference-adapter f/directory) (f/as "app-a" "alice")))))))

(deftest ^{:stratum 2} test-material-of-another-shape-is-refused
  (testing "given a line break in a field, a malformed timestamp or signature, a field missing or one added → invalid"
    (doseq [material [(tampered #(assoc % :request/idempotency-key "key-1\nkey-2"))
                      (tampered #(assoc % :request/content-type "application/json\r"))
                      (tampered #(assoc % :request/idempotency-key (str (char 0xD800))))
                      (tampered #(assoc % :request/target (str "/" (char 0xD800))))
                      (f/as "app-a\n" "alice")
                      (f/as "app-a" "alice" :timestamp "-1")
                      (update (f/as "app-a" "alice") :material/signature str/upper-case)
                      (dissoc (f/as "app-a" "alice") :material/request)
                      {:material/caller-id "app-a" :material/principal-id (s/id "alice")}
                      (assoc (f/as "app-a" "alice") :material/tenant-id "tenant-b")]]
      (is (= :invalid-input (:anomaly/type (login material))) (pr-str material))))
  (testing "given the signature sent as an unexpected key, at the top or in the request → invalid, without it"
    (let [sent (f/as "app-a" "alice")
          signature (:material/signature sent)]
      (doseq [material [(assoc sent signature true) (update sent :material/request assoc signature true)]]
        (is (= {:anomaly/type :invalid-input :anomaly/data {}}
               (select-keys (login material) [:anomaly/type :anomaly/data])))
        (is (not (leaks? (login material) signature))))))
  (testing "given a caller with no key → the bad-signature refusal, equal to a known caller's apart from the time"
    (let [unknown (login (f/as "app-z" "alice"))
          known (login (assoc (f/as "app-a" "alice") :material/signature (apply str (repeat 64 "0"))))]
      (is (= :anomalies.caller-identity/bad-signature (anomaly/subtype unknown)))
      (is (= (dissoc known :anomaly/at) (dissoc unknown :anomaly/at)))))
  (testing "given a caller with no key → its signature is still computed, so the refusal costs the same"
    (let [calls (atom 0)
          signed? request/signed?]
      (with-redefs [request/signed? (fn [& args] (swap! calls inc) (apply signed? args))]
        (login (f/as "app-z" "alice")))
      (is (= 1 @calls))))
  (testing "given a caller with no key that signs with the all-zero stand-in key → still bad-signature"
    (let [material (f/signed (f/unsigned "app-z" (s/id "alice")) (apply str (repeat 64 "0")))]
      (is (= :anomalies.caller-identity/bad-signature (anomaly/subtype (login material)))))))

(deftest ^{:stratum 2} test-no-refusal-holds-a-key-or-signature
  (testing "given each way a request is refused → no key and no signature in the refusal"
    (doseq [material [(tampered #(assoc % :request/method "PUT"))
                      (f/as "app-a" "alice" :timestamp (f/at-offset (inc shipped-skew-seconds)))
                      (f/as "app-z" "alice")
                      (f/as "app-a" "erin")
                      (tampered #(assoc % :request/idempotency-key "key-1\nkey-2"))
                      (assoc (f/as "app-a" "alice") :material/signature (get f/signing-keys "app-a"))]]
      (let [refusal (login material)]
        (is (anomaly/anomaly? refusal))
        (is (not (leaks? refusal (:material/signature material))) (pr-str refusal))))))
