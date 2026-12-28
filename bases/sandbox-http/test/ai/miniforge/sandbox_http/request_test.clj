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
(ns ai.miniforge.sandbox-http.request-test
  (:require
   [ai.miniforge.sandbox-http.request :as request]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} id (random-uuid))

(def ^{:stratum 0} signature (apply str (repeat 64 "1")))

(def ^{:stratum 0} digest "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a")

(defn ^{:stratum 0} post [fields]
  {:method "POST" :target "/v1/plans" :headers fields :body (.getBytes "{}" "UTF-8")})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} headers
  [["X-Miniforge-Caller" "operator"] ["x-miniforge-principal" (str id)]
   ["X-Miniforge-Timestamp" "1765454400"] ["x-miniforge-signature" signature]
   ["Content-Type" "application/json"] ["Idempotency-Key" "Case_Sensitive"]])

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} capture-exact-observed-bytes-and-header-values
  (let [input (post headers)
        result (request/capture 2 input)]
    (aset-byte (:body input) 0 (byte 0))
    (is (= [123 125] (vec (:body result))))
    (is (= {:material/caller-id "operator" :material/principal-id id
            :material/timestamp "1765454400" :material/signature signature
            :material/request {:request/method "POST" :request/target "/v1/plans"
                               :request/idempotency-key "Case_Sensitive"
                               :request/content-type "application/json" :request/body-sha256 digest}}
           (:proof result)))
    (is (nil? (request/capture 1 (post headers))))
    (is (nil? (request/capture 0 (post headers))))))

(deftest ^{:stratum 2} reject-ambiguous-or-invalid-input
  (doseq [pair headers]
    (is (nil? (request/capture 8 (update (post headers) :headers conj pair)))))
  (doseq [extra [["IDEMPOTENCY-KEY" "Case_Sensitive"] ["content-type" "text/plain"]
                 ["Sandbox-Event-Version" "1.0, 1.0"] ["Content-Encoding" "gzip"]
                 ["x-extra" "value\r\nX-Extra: z"] [" bad name" "x"]
                 ["x" nil] ["x"] nil]]
    (is (nil? (request/capture 8 (update (post headers) :headers conj extra)))))
  (doseq [[pos value] [[0 "a,b"] [1 "1-1-1-1-1"] [1 "aaaaaaaa-1111-1111-1111-11111111111A"]
                        [2 " 1"] [2 "1,2"] [3 (str signature "\n")] [5 "a,b"]]]
    (is (nil? (request/capture 8 (assoc-in (post headers) [:headers pos 1] value)))))
  (doseq [input [nil (sorted-map "method" 1) (assoc (post headers) :body "{}") (assoc (post headers) :method "PUT")
                 (assoc (post headers) :target "/v1/plans\nPOST") (assoc (post headers) :target "https://localhost/v1/plans")
                 (assoc (post headers) :headers (into {} headers)) (assoc (post headers) :principal id)]]
    (is (nil? (request/capture 8 input)))))
