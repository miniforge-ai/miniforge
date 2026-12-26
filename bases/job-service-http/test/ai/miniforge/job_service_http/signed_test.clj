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
(ns ai.miniforge.job-service-http.signed-test
  "The signed adapter's material, read from a request's headers and body."
  (:require
   [ai.miniforge.job-service-http.signed :as signed]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.charset StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} principal "9f1c3a52-6b0e-4d7a-8c21-5e4f30b7a9d6")

(defn ^{:stratum 0} view
  [headers body]
  {:http/method "POST" :http/target "/v1/jobs?x=1" :http/headers headers
   :http/body (.getBytes ^String body StandardCharsets/UTF_8)})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} headers
  {"x-miniforge-caller" "app-a" "x-miniforge-principal" principal "x-miniforge-timestamp" "1797076800"
   "x-miniforge-signature" (apply str (repeat 64 "a")) "idempotency-key" "key-1" "content-type" "application/json"
   "accept" "application/json"})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-material-is-read-from-headers-and-body
  (testing "given every signed header → each field, the request as received, and the body's SHA-256"
    (is (= {:material/caller-id "app-a" :material/principal-id (parse-uuid principal)
            :material/timestamp "1797076800" :material/signature (apply str (repeat 64 "a"))
            :material/request {:request/method "POST" :request/target "/v1/jobs?x=1"
                               :request/idempotency-key "key-1" :request/content-type "application/json"
                               :request/body-sha256 "2c26b46b68ffc68ff99b453c1d30413413422d706483bfa0f98a5e886266e7ae"}}
           (signed/material (view headers "foo")))))
  (testing "given no headers and no body → no fields, only the request"
    (is (= {:material/request {:request/method "POST" :request/target "/v1/jobs?x=1"
                               :request/body-sha256 "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"}}
           (signed/material (view {} ""))))))

(deftest ^{:stratum 2} test-only-the-signed-form-of-a-principal-is-read-as-one
  (testing "given a principal header in any form but lowercase hyphenated → its text, which the adapter refuses"
    (doseq [text [(str/upper-case principal) (str/replace principal "-" "") (str "{" principal "}") "alice" ""]]
      (is (= text (:material/principal-id (signed/material (view (assoc headers "x-miniforge-principal" text) ""))))
          text))))

(comment
  (signed/material (view headers "")))
