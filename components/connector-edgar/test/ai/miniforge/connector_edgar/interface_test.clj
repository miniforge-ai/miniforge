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
(ns ai.miniforge.connector-edgar.interface-test
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.connector-edgar.impl :as impl]
            [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} connect-validates-config-test
  (testing "do-connect requires form-type, user-agent, aggregation"
    (is (thrown? Exception (impl/do-connect {} nil)))
    (is (thrown? Exception (impl/do-connect {:edgar/form-type "4"} nil)))
    (is (thrown? Exception
                 (impl/do-connect {:edgar/form-type "4"
                                   :edgar/user-agent "Test/1.0"} nil)))))

(deftest ^{:stratum 0} connect-close-lifecycle-test
  (testing "connect and close work"
    (let [config {:edgar/form-type   "4"
                  :edgar/user-agent  "Test/1.0 test@test.com"
                  :edgar/aggregation :monthly-buy-sell-ratio}
          result (impl/do-connect config nil)]
      (is (string? (:connection/handle result)))
      (is (= :connected (:connector/status result)))
      (let [close-result (impl/do-close (:connection/handle result))]
        (is (= :closed (:connector/status close-result)))))))

(deftest ^{:stratum 0} extract-form4-transactions-test
  (testing "extracts P and S transactions from Form 4 XML"
    (let [xml-str "<?xml version=\"1.0\"?>
<ownershipDocument>
  <nonDerivativeTable>
    <nonDerivativeTransaction>
      <transactionAmounts>
        <transactionShares><value>1000</value></transactionShares>
        <transactionPricePerShare><value>50.00</value></transactionPricePerShare>
        <transactionAcquiredDisposedCode><value>A</value></transactionAcquiredDisposedCode>
      </transactionAmounts>
      <transactionCoding>
        <transactionCode>P</transactionCode>
      </transactionCoding>
    </nonDerivativeTransaction>
    <nonDerivativeTransaction>
      <transactionAmounts>
        <transactionShares><value>500</value></transactionShares>
        <transactionPricePerShare><value>55.00</value></transactionPricePerShare>
        <transactionAcquiredDisposedCode><value>D</value></transactionAcquiredDisposedCode>
      </transactionAmounts>
      <transactionCoding>
        <transactionCode>S</transactionCode>
      </transactionCoding>
    </nonDerivativeTransaction>
    <nonDerivativeTransaction>
      <transactionAmounts>
        <transactionShares><value>200</value></transactionShares>
        <transactionPricePerShare><value>48.00</value></transactionPricePerShare>
      </transactionAmounts>
      <transactionCoding>
        <transactionCode>A</transactionCode>
      </transactionCoding>
    </nonDerivativeTransaction>
  </nonDerivativeTable>
</ownershipDocument>"
          txns (#'impl/extract-form4-transactions (.getBytes xml-str "UTF-8") #{"P" "S"})]
      (is (= 2 (count txns)))
      (is (= "P" (:code (first txns))))
      (is (= 1000.0 (:shares (first txns))))
      (is (= "S" (:code (second txns))))
      (is (= 500.0 (:shares (second txns)))))))

(deftest ^{:stratum 0} extract-form4-transactions-invalid-xml-test
  (testing "invalid XML returns empty"
    (let [txns (#'impl/extract-form4-transactions (.getBytes "not xml" "UTF-8") #{"P" "S"})]
      (is (empty? txns)))))

(deftest ^{:stratum 0} monthly-windows-test
  (testing "generates monthly windows from start date"
    (let [windows (#'impl/monthly-windows "2026-01-01")]
      (is (pos? (count windows)))
      (is (= "2026-01-01" (first (first windows))))
      ;; Each window is [start end]
      (doseq [[s e] windows]
        (is (string? s))
        (is (string? e))))))

(deftest ^{:stratum 0} discover-test
  (testing "discover returns form type info"
    (let [config {:edgar/form-type   "4"
                  :edgar/user-agent  "Test/1.0"
                  :edgar/aggregation :monthly-buy-sell-ratio}
          handle (:connection/handle (impl/do-connect config nil))
          result (impl/do-discover handle)]
      (is (= 1 (:discover/total-count result)))
      (is (= "4" (:schema/name (first (:schemas result)))))
      (impl/do-close handle))))

;; Migrated handle-lookup helper — connector boundaries return anomalies.
(deftest ^{:stratum 0} discover-returns-anomaly-on-unknown-handle-test
  (testing "do-discover returns an anomaly with :handle when handle is missing"
    (let [result (impl/do-discover "no-such-handle")]
      (is (response/anomaly-map? result))
      (is (= :anomalies/not-found (:anomaly/category result)))
      (is (= "no-such-handle" (:handle result))))))

(deftest ^{:stratum 0} extract-returns-anomaly-on-unknown-handle-test
  (testing "do-extract returns an anomaly with :handle when handle is missing"
    (let [result (impl/do-extract "no-such-handle" {})]
      (is (response/anomaly-map? result))
      (is (= :anomalies/not-found (:anomaly/category result)))
      (is (= "no-such-handle" (:handle result))))))
