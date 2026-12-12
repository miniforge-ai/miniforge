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

(comment
  (test-routing-and-parameters))
