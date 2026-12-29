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
(ns ai.miniforge.pipeline-runner.delivery-test
  "A publish stage completes only when its sink acknowledged every record,
   and says what became of each one otherwise."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.pipeline-runner.interface :as runner]
   [ai.miniforge.response.interface :as response]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private records [{:key "a"} {:key "b"} {:key "c"}])

(def ^{:stratum 0} ^:private unavailable
  (response/make-anomaly :anomalies/unavailable "the sink is down" {}))

(def ^{:stratum 0} ^:private refused
  "An anomaly in the shape that has a type and no category."
  (anomaly/anomaly :unavailable "the sink is down" {}))

(def ^{:stratum 0} ^:private connected {:connection/handle :sink :connector/status :connected})

(defn- ^{:stratum 0} stage [family dependencies]
  (let [datasets [(random-uuid)]]
    {:stage/id              (random-uuid)
     :stage/name            (name family)
     :stage/family          family
     :stage/connector-ref   :conn/sink
     :stage/input-datasets  (if (= :ingest family) [] datasets)
     :stage/output-datasets (if (= :publish family) [] datasets)
     :stage/dependencies    dependencies}))

(defn- ^{:stratum 0} one-of-each
  "The first record acknowledged, the second failed, the third unknown."
  [[a b c]]
  (conn/publish-result [(conn/receipt a :acknowledged)
                        (conn/receipt b :failed "quota exceeded")
                        (conn/receipt c :unknown)]))

(defn- ^{:stratum 0} sink
  "A connector that answers connect with `connection`, serves `extracted` as
   a source and answers a publish with (answer record-ids)."
  [connection extracted answer]
  (reify
    conn/Connector
    (connect [_ _config _auth] connection)
    (close [_ _handle] {:connector/status :closed})
    conn/SourceConnector
    (discover [_ _handle _opts] {:schemas [] :discover/total-count 0})
    (extract [_ _handle _schema-name _opts]
      {:records extracted :extract/cursor nil :extract/has-more false})
    (checkpoint [_ _handle _connector-id _cursor-state] {:checkpoint/status :committed})
    conn/SinkConnector
    (publish [_ _handle _schema-name _records opts] (answer (:publish/record-ids opts)))))

(defrecord ^{:stratum 0} ModeSink [connection handed]
  conn/Connector
  (connect [_ _config _auth] connection)
  (close [_ _handle] {:connector/status :closed})

  conn/SinkConnector
  (publish [_ _handle _schema-name _records opts]
    (reset! handed (:publish/mode opts))
    (conn/acknowledge-all (:publish/record-ids opts))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} publish-with
  ([connection answer] (publish-with (stage :publish []) records connection answer {}))
  ([publish rs connection answer context]
   (runner/execute-stage publish {:conn/sink (sink connection rs answer)} context
                         {:datasets {"ingest" rs} :records rs})))

(defn- ^{:stratum 1} run-with
  "Run a pipeline that ingests `records` and publishes them to a sink that
   gives `answer`."
  [answer]
  (let [ingest (stage :ingest [])]
    (runner/execute-pipeline
     {:pipeline/id              (random-uuid)
      :pipeline/name            "Deliveries"
      :pipeline/version         "1.0.0"
      :pipeline/stages          [ingest (stage :publish [(:stage/id ingest)])]
      :pipeline/mode            :full-refresh
      :pipeline/input-datasets  []
      :pipeline/output-datasets []}
     {:conn/sink (sink connected records answer)}
     {})))

(defn- ^{:stratum 1} mode-handed
  "The :publish/mode that a publish stage with `config` hands its sink."
  [config]
  (let [handed (atom :nothing)
        stage  (assoc (stage :publish []) :stage/config config)]
    (runner/execute-stage stage {:conn/sink (->ModeSink connected handed)} {} {:datasets {} :records records})
    @handed))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-sink-that-refuses-an-empty-batch-fails-the-stage
  (doseq [answer [unavailable refused]]
    (testing (str "no records, and the sink answers " (pr-str (keys answer)) " → the stage does not complete")
      (let [result (publish-with (stage :publish []) [] connected (constantly answer) {})]
        (is (= :failed (:status result)))
        (is (nil? (:publish/accounted? result)))
        (is (= "the sink is down" (:error-message result)))))))

(deftest ^{:stratum 2} test-a-failed-spawn-keeps-the-deliveries
  (testing "the sink acknowledged every record, then the stage's spawn fn threw an error a retry may clear → no retry is suggested"
    (let [publish (assoc-in (stage :publish []) [:stage/config :stage/spawn-fn] :notes)
          throws  (fn [_ _] (throw (ex-info "timed out" {:anomaly/category :anomalies/timeout})))
          result  (publish-with publish records connected conn/acknowledge-all {:spawn-fns {:notes throws}})]
      (is (= :failed (:status result)))
      (is (= "timed out" (:error-message result)))
      (is (= [:delivered :delivered :delivered] (map :record/delivery (:publish/deliveries result))))
      (is (true? (:publish/accounted? result)))
      (is (= :permanent-failure (get-in result [:stage/outcome :stage.outcome/kind]))))))

(deftest ^{:stratum 2} test-each-receipt-becomes-a-delivery
  (testing "no records, and the sink answers with an empty list of receipts → the stage completes, accounted for"
    (let [result (publish-with (stage :publish []) [] connected conn/acknowledge-all {})]
      (is (= [:completed [] true] ((juxt :status :publish/deliveries :publish/accounted?) result)))))
  (doseq [answer [nil {} {:publish/receipts nil}]]
    (testing (str "no records, and the sink answers " (pr-str answer) " → the stage completes, with no account")
      (let [result (publish-with (stage :publish []) [] connected (constantly answer) {})]
        (is (= [:completed [] nil] ((juxt :status :publish/deliveries :publish/accounted?) result))))))
  (testing "no records, and the sink answers with something that is no map → no account, whatever it holds"
    (let [answer (java.util.HashMap. {:publish/receipts []})
          result (publish-with (stage :publish []) [] connected (constantly answer) {})]
      (is (= [:completed [] nil] ((juxt :status :publish/deliveries :publish/accounted?) result)))))
  (testing "every record acknowledged → the stage completes, with each record delivered"
    (let [result (publish-with connected conn/acknowledge-all)]
      (is (= :completed (:status result)))
      (is (= [:delivered :delivered :delivered] (map :record/delivery (:publish/deliveries result))))))
  (testing "one record failed and one unknown → the stage fails and names each, in the records' order"
    (let [result (publish-with connected one-of-each)]
      (is (= :failed (:status result)))
      (is (= :delivery (:error-kind result)))
      (is (true? (:publish/accounted? result)))
      (is (= [{:record/id "0" :record/delivery :delivered}
              {:record/id "1" :record/delivery :failed :delivery/error "quota exceeded"}
              {:record/id "2" :record/delivery :unknown}]
             (:publish/deliveries result)))
      (is (= :permanent-failure (get-in result [:stage/outcome :stage.outcome/kind]))))))

(deftest ^{:stratum 2} test-records-a-sink-did-not-account-for-are-unknown
  (doseq [[description answer error-key expected]
          [["receipts with one missing" (comp conn/acknowledge-all rest) :error-kind :receipts]
           ["only counts" (constantly {:publish/records-written 3 :publish/records-failed 0}) :error-kind :receipts]
           ["an anomaly a retry may clear" (constantly unavailable) :anomaly/category :anomalies/unavailable]
           ["an anomaly without a category" (constantly refused) :error-message "the sink is down"]
           ["an exception" (fn [_] (throw (ex-info "connection reset" {}))) :error-message "connection reset"]]]
    (testing (str "a sink that answers with " description " → the stage fails, every delivery is unknown, and no retry is suggested")
      (let [result (publish-with connected answer)]
        (is (= :failed (:status result)))
        (is (= expected (get result error-key)))
        (is (nil? (:publish/accounted? result)))
        (is (= [:unknown :unknown :unknown] (map :record/delivery (:publish/deliveries result))))
        (is (= :permanent-failure (get-in result [:stage/outcome :stage.outcome/kind])))))))

(deftest ^{:stratum 2} test-a-sink-that-never-connected-got-no-records
  (testing "connect answers unavailable → no deliveries, so the stage may be retried"
    (let [result (publish-with unavailable conn/acknowledge-all)]
      (is (= :failed (:status result)))
      (is (nil? (:publish/deliveries result)))
      (is (= :transient-failure (get-in result [:stage/outcome :stage.outcome/kind])))))
  (testing "connect answers an anomaly without a category → the sink is given nothing either"
    (let [result (publish-with refused conn/acknowledge-all)]
      (is (= [:failed "the sink is down" nil]
             ((juxt :status :error-message :publish/deliveries) result))))))

(deftest ^{:stratum 2} test-a-run-fails-when-a-delivery-is-not-confirmed
  (testing "a sink that failed one record and lost track of another → the run fails and its stage run keeps the deliveries"
    (let [result (run-with one-of-each)
          run    (:pipeline-run result)]
      (is (false? (:success? result)))
      (is (= :failed (:pipeline-run/status run)))
      (is (= [:delivered :failed :unknown]
             (map :record/delivery (:publish/deliveries (last (:pipeline-run/stage-runs run))))))))
  (testing "a sink that acknowledged every record → the run completes"
    (is (= :completed (get-in (run-with conn/acknowledge-all) [:pipeline-run :pipeline-run/status])))))

(deftest ^{:stratum 2} test-the-sink-is-handed-the-mode-as-the-stage-has-it
  (testing "no mode, :overwrite and one written as nil → :append, :overwrite and nil, which the recovery rules read too"
    (is (= [:append :overwrite nil] (map mode-handed [{} {:publish-mode :overwrite} {:publish-mode nil}])))))
