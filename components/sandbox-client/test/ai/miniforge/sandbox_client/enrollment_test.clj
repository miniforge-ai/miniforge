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
(ns ai.miniforge.sandbox-client.enrollment-test
  (:require
   [ai.miniforge.identity-federation.interface :as federation]
   [ai.miniforge.sandbox-client.interface :as client]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} mode [text]
  (into-array FileAttribute [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString text))]))

(def ^{:stratum 0} enrollment
  (let [tenant (random-uuid)]
    {:identity/caller "operator"
     :identity/tenant {:tenant/id tenant :tenant/kind :operator :tenant/display-name "Example" :tenant/created-at #inst "2026"}
     :identity/principal {:principal/id (random-uuid) :principal/tenant-id tenant
                          :principal/kind :human :principal/display-name "Owner"}}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} sign-only-after-checking-the-command
  (let [at (Instant/now)
        invalid (.getBytes "{}" "UTF-8")]
    (with-redefs [federation/sign-local (fn [& _] (is false "Unexpected key access"))]
      (doseq [cmd [[:create "x" invalid] [:exec "E" "x" invalid] [:inspect "../"] [:status "invalid"]
                   [:catalog "other"] [:create "x" (byte-array 2049)]]]
        (is (nil? (client/enrolled-request enrollment nil at 2048 cmd)))))))

(deftest ^{:stratum 1} enrolled-operator-signs-typed-requests
  (let [directory (Files/createTempDirectory "request-" (mode "rwx------"))
        path (.resolve directory "credential")
        owner {:caller "operator" :principal (get-in enrollment [:identity/principal :principal/id])}
        body (.getBytes "{\"version\":\"1.0\",\"arguments\":{\"confirm\":true},\"expectedRevision\":2}" "UTF-8")
        sign #(client/enrolled-request %1 path %2 2048 %3)]
    (try
      (is (nil? (sign enrollment (Instant/now) [:catalog])))
      (Files/createFile path (mode "rw-------"))
      (doseq [key [(apply str (repeat 8 "a11ce224")) (apply str (repeat 8 "a11ce225"))]]
        (locking federation/local-credential-lock (spit (.toFile path) key))
        (doseq [command [[:destroy "E" "key" body] [:status (random-uuid)] [:capabilities]]]
          (let [at (Instant/now)
                signed (sign enrollment at command)
                reference (client/request owner key at 2048 command)]
            (is (some? reference))
            (is (= (dissoc reference :body) (dissoc signed :body)))
            (is (= (seq (:body reference)) (seq (:body signed))))))
        (is (nil? (sign enrollment Instant/EPOCH [:catalog])))
        (is (nil? (sign (assoc enrollment :roles [:admin]) (Instant/now) [:catalog]))))
      (finally (Files/deleteIfExists path) (Files/deleteIfExists directory)))))

(deftest ^{:stratum 1} invalid-enrollment-cannot-select-a-signer
  (let [foreign (sorted-map "id" "other")]
    (with-redefs [federation/sign-local (fn [& _] (is false "Unexpected key access"))]
      (doseq [bad [nil foreign (assoc enrollment :identity/principal foreign)
                   (assoc enrollment :identity/caller "../another")
                   (assoc-in enrollment [:identity/principal :principal/id] "unknown")]]
        (is (nil? (client/enrolled-request bad nil (Instant/now) 2048 [:catalog])))))))
