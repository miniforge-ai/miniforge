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
(ns ai.miniforge.identity-federation.local-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.identity-federation.interface :as federation]
   [ai.miniforge.runtime-signing.interface :as signing]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} credentials [mode]
  (into-array FileAttribute [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString mode))]))

(def ^{:stratum 0} key-text
  "Synthetic single-use test credential."
  (apply str (repeat 8 "a11ce224")))

(def ^{:stratum 0} owner
  (let [tenant (random-uuid)]
    {:identity/caller "operator"
     :identity/tenant {:tenant/id tenant :tenant/kind :operator :tenant/display-name "Example" :tenant/created-at #inst "2026"}
     :identity/principal {:principal/id (random-uuid) :principal/tenant-id tenant
                          :principal/kind :human :principal/display-name "Owner"}}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} signed [key]
  (let [material {:material/caller-id "operator"
                  :material/principal-id (get-in owner [:identity/principal :principal/id])
                  :material/timestamp (str (.getEpochSecond (Instant/now)))
                  :material/request {:request/method "GET" :request/target "/v1/definitions"
                                     :request/body-sha256 (apply str (repeat 64 "0"))}}]
    (assoc material :material/signature (caller/request-signature key material))))

(defn- ^{:stratum 1} reject-other-callers [path proof authenticate]
  (doseq [bad [nil (sorted-map "caller" "operator") (assoc proof :material/request (sorted-map "method" "POST"))
               {:material/caller-id "operator"} (dissoc proof :material/signature)
               (assoc-in proof [:material/request :request/method] "POST")
               (assoc-in proof [:material/request :request/target] "/v1/environments")
               (assoc-in proof [:material/request :request/idempotency-key] "different")
               (assoc-in proof [:material/request :request/body-sha256] (apply str (repeat 64 "a")))
               (assoc proof :material/principal-id (random-uuid))]]
    (is (anomaly/anomaly? (authenticate bad))))
  (doseq [invalid [(assoc owner :roles #{:admin})
                   (assoc-in owner [:identity/tenant :tenant/kind] :customer-org)
                   (assoc-in owner [:identity/principal :principal/tenant-id] (random-uuid))]]
    (is (anomaly/anomaly? (federation/authenticate-local invalid path proof)))))

(defn- ^{:stratum 1} reject-aliases [dir path proof authenticate]
  (let [alias (.resolve dir "copy")]
    (try
      (Files/createLink alias path)
      (is (anomaly/anomaly? (authenticate proof)))
      (finally (Files/deleteIfExists alias))))
  (let [link (.resolve dir "link")]
    (try
      (Files/createSymbolicLink link path (make-array FileAttribute 0))
      (is (anomaly/anomaly? (federation/authenticate-local owner link proof)))
      (finally (Files/deleteIfExists link)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} require-private-current-operator-credential
  (let [dir (Files/createTempDirectory "sandbox-owner-" (credentials "rwx------"))
        path (.resolve dir "credential")
        proof (signed key-text)
        authenticate #(federation/authenticate-local owner path %)]
    (try
      (is (anomaly/anomaly? (authenticate proof)))
      (Files/createFile path (credentials "rw-------"))
      (spit (.toFile path) key-text)
      (reject-other-callers path proof authenticate)
      (reject-aliases dir path proof authenticate)
      (with-redefs [signing/process-owner (constantly nil)]
        (is (anomaly/anomaly? (authenticate proof))))
      (let [expired (assoc proof :material/timestamp "1700000000")]
        (is (anomaly/anomaly? (authenticate (assoc expired :material/signature (caller/request-signature key-text expired))))))
      (Files/setPosixFilePermissions dir (PosixFilePermissions/fromString "rwxr-x---"))
      (is (anomaly/anomaly? (authenticate proof)))
      (Files/setPosixFilePermissions dir (PosixFilePermissions/fromString "rwx------"))
      (let [probe signing/process-owner
            checked (fn [f] (fn [& args] (is (Thread/holdsLock federation/local-credential-lock)) (apply f args)))]
        (with-redefs [signing/process-owner (checked probe) caller/authenticate (checked caller/authenticate)]
          (is (= owner (authenticate proof)))))
      (is (= owner (authenticate (into (sorted-map) proof))))
      (Files/setPosixFilePermissions path (PosixFilePermissions/fromString "rw-r-----"))
      (is (anomaly/anomaly? (authenticate proof)))
      (Files/setPosixFilePermissions path (PosixFilePermissions/fromString "rw-------"))
      (doseq [replacement [(str key-text "0") (subs key-text 1) (apply str (repeat 8 "a11ce225"))]]
        (locking federation/local-credential-lock (spit (.toFile path) replacement))
        (is (anomaly/anomaly? (authenticate proof))))
      (is (= owner (authenticate (signed (apply str (repeat 8 "a11ce225"))))))
      (finally (Files/deleteIfExists path) (Files/deleteIfExists dir)))))

(deftest ^{:stratum 2} sign-for-the-enrolled-owner-alone
  (let [dir (Files/createTempDirectory "local-sign-" (credentials "rwx------"))
        path (.resolve dir "credential")
        proof (signed key-text)
        material (dissoc proof :material/signature)
        sign #(federation/sign-local owner path %)
        rejected? #(and (anomaly/anomaly? %) (= {} (:anomaly/data %)))]
    (try
      (is (rejected? (sign material)))
      (Files/createFile path (credentials "rw-------"))
      (spit (.toFile path) key-text)
      (let [check caller/request-signature
            probe (fn [key data]
                    (is (Thread/holdsLock federation/local-credential-lock))
                    (check key data))]
        (with-redefs [caller/request-signature probe]
          (is (= (:material/signature proof) (sign material)))))
      (let [refusal (anomaly/anomaly :fault "private" {})]
        (with-redefs [caller/signed-reference-adapter (constantly refusal)
                      caller/request-signature (fn [& _] (is false "signing after adapter refusal"))]
          (is (rejected? (sign material))))
        (with-redefs [caller/request-signature (constantly refusal)
                      caller/authenticate (fn [& _] (is false "verification after signing refusal"))]
          (is (rejected? (sign material))))
        (with-redefs [caller/authenticate (constantly refusal)]
          (is (rejected? (sign material)))))
      (with-redefs [caller/request-signature (fn [_ _] (is false "invalid request reached signer"))]
        (doseq [bad [(assoc-in material [:material/request :request/target] "/x\n")
                     (assoc material :material/extra 1)
                     (assoc material :material/timestamp "unknown")
                     (assoc-in material [:material/request :request/method] 42)]]
          (is (rejected? (sign bad)))))
      (doseq [bad [proof nil (sorted-map "user" 1) (assoc material :material/timestamp "1")
                   (assoc material :material/caller-id "other")
                   (assoc material :material/principal-id (random-uuid))
                   (assoc material :material/request (sorted-map "method" "POST"))
                   (assoc-in material [:material/request :request/unknown] "extra")
                   (assoc-in material [:material/request :request/target] "/x\n")]]
        (is (rejected? (sign bad))))
      (doseq [bad [nil (assoc owner :grants [:read]) (assoc-in owner [:identity/principal :principal/kind] :agent)
                   (assoc-in owner [:identity/tenant :tenant/kind] :customer-org)]]
        (is (rejected? (federation/sign-local bad path material))))
      (with-redefs [signing/process-owner (constantly nil)]
        (is (rejected? (sign material))))
      (Files/setPosixFilePermissions path (PosixFilePermissions/fromString "rw-r-----"))
      (is (rejected? (sign material)))
      (Files/setPosixFilePermissions path (PosixFilePermissions/fromString "rw-------"))
      (locking federation/local-credential-lock (spit (.toFile path) (apply str (repeat 8 "a11ce225"))))
      (let [signature (sign material)]
        (is (string? signature))
        (is (not= (:material/signature proof) signature))
        (is (= owner (federation/authenticate-local owner path (assoc material :material/signature signature))))
        (is (anomaly/anomaly? (federation/authenticate-local owner path proof))))
      (finally (Files/deleteIfExists path) (Files/deleteIfExists dir)))))
