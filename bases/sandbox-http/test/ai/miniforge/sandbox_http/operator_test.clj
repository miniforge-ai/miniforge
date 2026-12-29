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
(ns ai.miniforge.sandbox-http.operator-test
  (:require
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.identity-federation.interface :as identity]
   [ai.miniforge.sandbox-http.local :as local]
   [ai.miniforge.sandbox-http.local-test :as view]
   [ai.miniforge.sandbox-http.request-test :as fixture]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.security MessageDigest)
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} owner
  (let [tenant (random-uuid)]
    {:identity/caller "operator"
     :identity/tenant {:tenant/id tenant :tenant/kind :operator :tenant/display-name "Example" :tenant/created-at #inst "2026"}
     :identity/principal {:principal/id fixture/id :principal/tenant-id tenant
                          :principal/kind :human :principal/display-name "Owner"}}))

(defn ^{:stratum 0} permissions [mode]
  (into-array FileAttribute [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString mode))]))

(defn ^{:stratum 0} sign [credential {:keys [method target body] :as raw}]
  (let [timestamp (str (.getEpochSecond (Instant/now)))
        digest (.digest (MessageDigest/getInstance "SHA-256") ^bytes body)
        request {:request/method method :request/target target
                 :request/body-sha256 (apply str (map #(format "%02x" (bit-and 255 %)) digest))}
        material {:material/caller-id "operator" :material/principal-id fixture/id :material/timestamp timestamp
                  :material/request (cond-> request
                                      (= "POST" method) (assoc :request/idempotency-key "Case_Sensitive"
                                                               :request/content-type "application/json"))}]
    (-> raw (assoc-in [:headers 2 1] timestamp)
        (assoc-in [:headers 3 1] (caller/request-signature credential material)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} enrolled-view [request]
  (assoc (view/receive request) :caller "operator" :tenant (get-in owner [:identity/tenant :tenant/id])))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} verify-current-operator-before-routing
  (let [dir (Files/createTempDirectory "sandbox-local-" (permissions "rwx------"))
        path (.resolve dir "credential")
        credential (apply str (repeat 8 "a11ce224"))
        replacement (apply str (repeat 8 "a11ce225"))
        send! #(local/read-local owner path 4096 %)
        list-view (view/get-view "/v1/environments?cursor=a")
        listing (sign credential list-view)
        create (sign credential (view/create-view))]
    (try
      (is (= 401 (send! listing)))
      (Files/createFile path (permissions "rw-------"))
      (spit (.toFile path) credential)
      (doseq [changed [(assoc listing :target "/v1/environments?cursor=b")
                       (assoc create :method "GET")
                       (assoc create :body (.getBytes "{}" "UTF-8"))
                       (assoc-in create [:headers 4 1] "Application/Json")
                       (assoc-in create [:headers 5 1] "case_sensitive")]]
        (is (= 401 (send! changed))))
      (is (= (enrolled-view create) (send! create)))
      (is (= (enrolled-view listing) (send! listing)))
      (locking identity/local-credential-lock (spit (.toFile path) replacement))
      (is (= 401 (send! listing)))
      (is (= 401 (send! create)))
      (is (= (enrolled-view listing) (send! (sign replacement list-view))))
      (finally (Files/deleteIfExists path) (Files/deleteIfExists dir)))))
