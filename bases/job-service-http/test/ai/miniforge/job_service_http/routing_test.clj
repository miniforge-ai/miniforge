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
(ns ai.miniforge.job-service-http.routing-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service-http.response :as response]
   [ai.miniforge.job-service-http.routes :as routes]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-routing-and-parameters
  (testing "given a matching route → its operation and parameter values"
    (is (= [:events {:run-id "run-a"}] ((juxt :op :params) (routes/matched :get "/v1/jobs/run-a/events"))))
    (is (true? (:public? (routes/matched :get "/v1/health/live")))))
  (testing "given a known path with the wrong method or a missing segment → allowed methods or no match"
    (is (= {:allowed #{:post}} (routes/matched :get "/v1/jobs")))
    (is (nil? (routes/matched :get "/v1/jobs//events"))))
  (testing "given a valid cursor, repeated cursor, or extra parameter → one parsed value or refusal"
    (is (= {"cursor" "2.ab"} (routes/query #{"cursor"} "cursor=2.ab")))
    (is (nil? (routes/query #{"cursor"} "cursor=2.ab&cursor=3.cd")))
    (is (nil? (routes/query #{"cursor"} "debug=true")))))

(deftest ^{:stratum 0} test-response-cache-and-retry-headers
  (let [reply (response/error :not-write-ready)]
    (is (= 503 (:status reply)))
    (is (= "no-store" (get-in reply [:headers "Cache-Control"])))
    (is (= (str response/retry-after-seconds) (get-in reply [:headers "Retry-After"]))))
  (is (= :internal (response/code {:anomaly/data {:job-service/error :unknown}}))))

(deftest ^{:stratum 0} test-unlisted-error-response
  (testing "given an unlisted or absent code → a 500 with the internal error body"
    (let [fallback (response/error :internal)]
      (is (= 500 (:status fallback)))
      (is (= :internal (:error (contract/read-value contract/ErrorBody (:body fallback)))))
      (doseq [unlisted [:forbidden :unknown nil]]
        (is (= fallback (response/error unlisted)))))))

(deftest ^{:stratum 0} test-response-record
  (testing "given a valid JobRef → the response carries the contract JSON and cache headers"
    (let [ref {:run-id (random-uuid)}
          {:keys [status headers body]} (response/record response/created contract/JobRef ref)]
      (is (= 201 status))
      (is (= {"Content-Type" "application/json" "Cache-Control" "no-store"} headers))
      (is (= ref (contract/read-value contract/JobRef body)))))
  (testing "given a record that violates the contract → a fault anomaly"
    (let [answer (response/record response/created contract/JobRef {})]
      (is (anomaly/anomaly? answer))
      (is (= [:fault :anomalies.job-contract/invalid-record]
             [(:anomaly/type answer) (anomaly/subtype answer)]))
      (is (nil? (:status answer))))))

(comment
  (test-routing-and-parameters))
