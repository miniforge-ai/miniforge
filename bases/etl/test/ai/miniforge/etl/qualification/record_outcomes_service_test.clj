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
(ns ai.miniforge.etl.qualification.record-outcomes-service-test
  "The gate's fake service takes the records it is given, and refuses a
   request whose ids are not theirs."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.etl.qualification.record-outcomes-service :as service]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private records
  "The records every request of these tests holds."
  [{:id "a" :value 1} {:id "b" :value 1}])

(def ^{:stratum 0} ^:private untouched
  "The state of a service that has taken nothing."
  @(service/new-service))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} publish!
  "What a sink over `service` answers when it is given `records` with
   `opts`. It does not take the records that `answers` says failed."
  [service answers opts]
  (conn/publish (service/->ServiceSink service answers nil) "service" "records" records opts))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-service-takes-the-records-it-is-given
  (testing "the ids beside the records are theirs → a receipt for each, and the service has the request"
    (let [service  (service/new-service)
          answer   (publish! service {"b" :failed} {:publish/record-ids ["a" "b"]})
          receipts (conn/check-receipts ["a" "b"] answer)]
      (is (= {"a" :acknowledged "b" :failed} (update-vals receipts :receipt/status)))
      (is (= {:requests [["a" "b"]] :taken {"a" 1}} @service)))))

(deftest ^{:stratum 2} test-the-service-refuses-ids-that-are-not-those-of-its-records
  (doseq [[why opts] [["no ids" {}]
                      ["an id too few" {:publish/record-ids ["a"]}]
                      ["the id of another record" {:publish/record-ids ["a" "c"]}]
                      ["the ids in another order" {:publish/record-ids ["b" "a"]}]]]
    (testing (str why " beside the records → an anomaly, and the service takes nothing")
      (let [service (service/new-service)]
        (is (anomaly/anomaly? (publish! service {} opts)))
        (is (= untouched @service))))))
