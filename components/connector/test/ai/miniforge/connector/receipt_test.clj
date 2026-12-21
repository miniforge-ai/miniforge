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
(ns ai.miniforge.connector.receipt-test
  "A sink's answer is accepted only when it has exactly one well-formed
   receipt for every record the sink was given."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.connector.interface :as conn]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private ids ["r-1" "r-2"])

(def ^{:stratum 0} ^:private acknowledged (conn/receipt "r-1" :acknowledged))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} problems-of
  "The [problem record-id] pairs in what checking `result` against `ids`
   returned."
  [result]
  (let [checked (conn/check-receipts ids result)]
    (when (anomaly/anomaly? checked)
      (mapv (juxt :receipt/problem :receipt/record-id)
            (get-in checked [:anomaly/data :receipt/problems])))))

(deftest ^{:stratum 1} test-receipts-for-every-record-are-accepted
  (testing "one receipt per record, in any order and with any status → receipts by record id"
    (let [failed (conn/receipt "r-2" :failed "quota exceeded")]
      (is (= {"r-1" acknowledged "r-2" failed}
             (conn/check-receipts ids (conn/publish-result [failed acknowledged]))))))
  (testing "a sink that wrote all or nothing → every record acknowledged"
    (is (= {"r-1" acknowledged "r-2" (conn/receipt "r-2" :acknowledged)}
           (conn/check-receipts ids (conn/acknowledge-all ids)))))
  (testing "no records and no receipts → nothing to account for"
    (is (= {} (conn/check-receipts [] (conn/acknowledge-all []))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-receipts-that-do-not-account-for-the-records-are-refused
  (doseq [[description receipts expected]
          [["a record with no receipt"
            [acknowledged]
            [[:receipt/missing "r-2"]]]
           ["the same receipt twice"
            [acknowledged acknowledged (conn/receipt "r-2" :failed)]
            [[:receipt/duplicate "r-1"]]]
           ["two statuses for one record"
            [acknowledged (conn/receipt "r-1" :failed) (conn/receipt "r-2" :acknowledged)]
            [[:receipt/contradictory "r-1"]]]
           ["a receipt for a record the sink was not given"
            [acknowledged (conn/receipt "r-2" :unknown) (conn/receipt "r-9" :acknowledged)]
            [[:receipt/unrequested "r-9"]]]
           ["a status that is not one"
            [acknowledged (conn/receipt "r-2" :written)]
            [[:receipt/malformed "r-2"] [:receipt/missing "r-2"]]]
           ["a receipt that is not a map"
            [acknowledged (conn/receipt "r-2" :acknowledged) "ok"]
            [[:receipt/malformed nil]]]]]
    (testing (str description " → an anomaly naming it")
      (is (= expected (problems-of (conn/publish-result receipts))))))
  (testing "an answer with no list of receipts → every record is missing one"
    (doseq [answer [nil {} {:publish/records-written 2} {:publish/receipts nil} :ok]]
      (is (= [[:receipt/missing "r-1"] [:receipt/missing "r-2"]] (problems-of answer)) (pr-str answer))))
  (testing "something other than a list under :publish/receipts → malformed, and every record is missing one"
    (is (= [[:receipt/malformed nil] [:receipt/missing "r-1"] [:receipt/missing "r-2"]]
           (problems-of {:publish/receipts 2}))))
  (testing "no records, and something other than a list under :publish/receipts → malformed"
    (is (= [{:receipt/problem :receipt/malformed :receipt/record-id nil}]
           (get-in (conn/check-receipts [] {:publish/receipts 2}) [:anomaly/data :receipt/problems])))))

(comment
  (problems-of {:publish/receipts 2}))
