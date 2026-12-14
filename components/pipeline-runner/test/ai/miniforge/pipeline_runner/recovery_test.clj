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
(ns ai.miniforge.pipeline-runner.recovery-test
  "A run that goes on from an earlier one sends only what that one left
   open, and accounts for every record of both."
  (:require
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.pipeline-runner.record-fixtures
    :refer [allow-partial checked-stages quality-pack result-after run sink stage unreachable-sink]]
   [ai.miniforge.schema.interface :as schema]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private records
  [{:id "a"} {:id "b" :ok? false} {:id "c"} {:id "d"}])

(defn- ^{:stratum 0} column
  "The value of `k` in each of the run's outcomes, by record id."
  [k finished]
  (into {} (map (juxt :record/id k)) (:pipeline-run/record-outcomes finished)))

(defn- ^{:stratum 0} publishing-as
  "The checked pipeline with `config` on its publish stage."
  [config]
  (conj (pop checked-stages) (stage "Publish" :publish config ["Check"])))

(defn- ^{:stratum 0} go-on
  "Run `stages` on `records` after the run `earlier`, with a sink answering
   `statuses`. Returns [run what-the-sink-was-given]."
  [earlier declared stages records statuses]
  (let [given (atom [])]
    [(:pipeline-run (result-after earlier declared stages records (sink given statuses))) @given]))

(defrecord ^{:stratum 0} WholeSink [given]
  conn/Connector
  (connect [_ _config _auth] {:connection/handle :sink :connector/status :connected})
  (close [_ _handle] {:connector/status :closed})

  conn/SinkConnector
  (publish [_ _handle _schema-name _records {:publish/keys [record-ids]}]
    (swap! given conj record-ids)
    (conn/acknowledge-all record-ids))

  conn/WholeOutputSink
  (whole-output? [_] true))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private left-open
  "A run that delivered a, whose rule rejected b, and whose sink failed c and
   could not say for d."
  (delay (run allow-partial checked-stages records (sink (atom []) {"c" :failed "d" :unknown}))))

(deftest ^{:stratum 1} test-a-sink-with-nothing-due-is-not-opened
  (testing "everything open is unknown and may not be repeated → the sink that cannot be reached is never asked"
    (let [earlier  (run allow-partial checked-stages [{:id "a"} {:id "d"}] (sink (atom []) {"d" :unknown}))
          finished (:pipeline-run (result-after earlier allow-partial checked-stages
                                                [{:id "a"} {:id "d"}] (unreachable-sink)))]
      (is (= :partial (:pipeline-run/status finished)))
      (is (= {"a" {"Publish" :delivered} "d" {"Publish" :unknown}} (column :record/deliveries finished))))))

(deftest ^{:stratum 1} test-a-recovery-with-nothing-published-fails
  (testing "the one earlier record was rejected and is gone → the run fails, and no sink is asked"
    (let [earlier          (run allow-partial checked-stages [{:id "b" :ok? false}] (sink (atom []) {}))
          [finished given] (go-on earlier allow-partial checked-stages [] {})]
      (is (= [:failed []] [(:pipeline-run/status finished) given]))
      (is (= {"b" :rejected} (column :record/verdict finished)))))
  (testing "the earlier run published a record beside it → :partial, though this one reads only the rejected one"
    (let [records          [{:id "a"} {:id "b" :ok? false}]
          earlier          (run allow-partial checked-stages records (sink (atom []) {}))
          [finished given] (go-on earlier allow-partial checked-stages (rest records) {})]
      (is (= [:partial []] [(:pipeline-run/status finished) given]))
      (is (= {"a" {"Publish" :delivered} "b" {}} (column :record/deliveries finished))))))

(deftest ^{:stratum 1} test-a-rejection-holds-until-its-record-is-read-again
  (let [declared {:pipeline/record-id :id}
        earlier  (run declared checked-stages [{:id "a"} {:id "b" :ok? false}] (sink (atom []) {}))]
    (testing "the rejected record is gone from the source → still nothing is published, and the run fails"
      (let [[finished given] (go-on earlier declared checked-stages [{:id "a"}] {})]
        (is (= :failed (:pipeline-run/status finished)))
        (is (= [] given))
        (is (= {"a" :accepted "b" :rejected} (column :record/verdict finished)))))
    (testing "the source has it corrected → both are published"
      (is (= [:completed [["a" "b"]]]
             (update (go-on earlier declared checked-stages [{:id "a"} {:id "b"}] {}) 0 :pipeline-run/status))))
    (testing "it was rejected beside a publish stage that was given it → that stage is not held back"
      (let [stages  [(stage "Ingest" :ingest {} [])
                     (stage "Publish" :publish {} ["Ingest"])
                     (stage "Check" :validate {:stage/quality-pack quality-pack} ["Ingest"])]
            earlier (run allow-partial stages [{:id "a"} {:id "b" :ok? false}] (sink (atom []) {"a" :failed}))]
        (is (= [["a"]] (second (go-on earlier declared stages [{:id "a"}] {}))))))))

(deftest ^{:stratum 1} test-a-complete-policy-completes-only-when-all-are-delivered
  (let [declared {:pipeline/record-id :id}
        records  [{:id "a"} {:id "c"}]
        earlier  (run declared checked-stages records (sink (atom []) {"c" :failed}))]
    (testing "the one failed delivery succeeds → :completed"
      (is (= [:completed [["c"]]]
             (update (go-on earlier declared checked-stages records {}) 0 :pipeline-run/status))))
    (testing "the record that failed is no longer read → it is still accounted for, and the run fails"
      (let [[finished given] (go-on earlier declared checked-stages [{:id "a"}] {})]
        (is (= [] given))
        (is (= :failed (:pipeline-run/status finished)))
        (is (= {"a" {"Publish" :delivered} "c" {"Publish" :failed}} (column :record/deliveries finished)))))))

(deftest ^{:stratum 1} test-a-publish-stage-that-is-not-spawned-again
  (testing "its record failed and is gone from the source, so nothing spawns the stage → the run fails and names it"
    (doseq [declared [{:pipeline/record-id :id} allow-partial]]
      (let [stages  [(stage "Ingest" :ingest {:stage/spawn-fn :one-publish :child/name "Archive"} [])]
            earlier (run declared stages [{:id "a"}] (sink (atom []) {"a" :failed}))
            result  (result-after earlier declared stages [] (sink (atom []) {}))]
        (is (schema/failed? result))
        (is (str/includes? (:error result) "Archive"))
        (is (= [:failed {"a" {"Archive" :failed}}]
               ((juxt :pipeline-run/status (partial column :record/deliveries)) (:pipeline-run result))))
        (is (= :completed (:pipeline-run/status (first (go-on earlier declared stages [{:id "a"}] {})))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-only-open-deliveries-are-sent-again
  (testing "one record delivered, one rejected, one failed and one unknown → only the failed one is sent, and the rest stand"
    (let [[finished given] (go-on @left-open allow-partial checked-stages records {})]
      (is (= [["c"]] given))
      (is (= :partial (:pipeline-run/status finished)))
      (is (= (:pipeline-run/id @left-open) (:pipeline-run/recovers finished)))
      (is (= {"a" {"Publish" :delivered} "b" {} "c" {"Publish" :delivered} "d" {"Publish" :unknown}}
             (column :record/deliveries finished)))
      (is (= (column :record/verdict @left-open) (column :record/verdict finished)))))
  (testing "a stage that says a repeat does no harm → the unknown one is sent too"
    (let [[finished given] (go-on @left-open allow-partial (publishing-as {:publish/repeatable? true}) records {})]
      (is (= [["c" "d"]] given))
      (is (= {"Publish" :delivered} (get (column :record/deliveries finished) "d"))))))

(deftest ^{:stratum 2} test-a-recovery-can-be-recovered
  (testing "the sink fails the same record again, then takes it → sent once each time, and the confirmed one never"
    (let [[again given-1] (go-on @left-open allow-partial checked-stages records {"c" :failed})
          [last given-2]  (go-on again allow-partial checked-stages records {})]
      (is (= [[["c"]] [["c"]]] [given-1 given-2]))
      (is (= :failed (get-in (column :record/deliveries again) ["c" "Publish"])))
      (is (= :delivered (get-in (column :record/deliveries last) ["c" "Publish"])))
      (is (= :delivered (get-in (column :record/deliveries last) ["a" "Publish"]))))))

(deftest ^{:stratum 2} test-earlier-deliveries-outlive-a-recovery-that-fails
  (testing "the sink cannot be reached this time → the run fails, and what the earlier run delivered is still delivered"
    (let [finished (:pipeline-run (result-after @left-open allow-partial checked-stages records (unreachable-sink)))]
      (is (= :failed (:pipeline-run/status finished)))
      (is (= (column :record/deliveries @left-open) (column :record/deliveries finished))))))

(deftest ^{:stratum 2} test-a-rejected-record-that-is-gone-is-still-accounted-for
  (testing "the source no longer returns the record a rule rejected → its outcome stays, and the run is :partial"
    (let [read-now       (into [] (remove (comp #{"b"} :id)) records)
          [finished _given] (go-on @left-open allow-partial checked-stages read-now {})]
      (is (= :partial (:pipeline-run/status finished)))
      (is (= (column :record/verdict @left-open) (column :record/verdict finished)))))
  (testing "its only delivery was to a target that is now written again without it → no outcome"
    (let [stages           (publishing-as {:publish-mode :overwrite})
          [finished _given] (go-on @left-open allow-partial stages (pop records) {})]
      (is (= #{"a" "b" "c"} (set (keys (column :record/verdict finished)))))))
  (testing "a rule on another branch had rejected it → the rejection stays, and the run is :partial"
    (let [stages  [(stage "Ingest" :ingest {} [])
                   (stage "Publish" :publish {:publish-mode :overwrite} ["Ingest"])
                   (stage "Check" :validate {:stage/quality-pack quality-pack} ["Ingest"])]
          earlier (run allow-partial stages (take 2 records) (sink (atom []) {}))
          [finished _given] (go-on earlier allow-partial stages (take 1 records) {})]
      (is (= :partial (:pipeline-run/status finished)))
      (is (= ["b" :rejected {}] (-> (:pipeline-run/record-outcomes finished)
                                    peek
                                    ((juxt :record/id :record/verdict :record/deliveries))))))))

(deftest ^{:stratum 2} test-a-target-that-was-not-written-again-keeps-what-it-had
  (testing "the stage overwrites its target but its sink cannot be reached → what the earlier run delivered is still there"
    (let [stages   (publishing-as {:publish-mode :overwrite})
          finished (:pipeline-run (result-after @left-open allow-partial stages (pop records) (unreachable-sink)))]
      (is (= :failed (:pipeline-run/status finished)))
      (is (= (column :record/deliveries @left-open) (column :record/deliveries finished)))))
  (testing "a rejected record stops the stage before it calls its sink → the same"
    (let [stages   (publishing-as {:publish-mode :overwrite})
          finished (:pipeline-run (result-after @left-open {:pipeline/record-id :id} stages records (sink (atom []) {})))]
      (is (= :failed (:pipeline-run/status finished)))
      (is (= (column :record/deliveries @left-open) (column :record/deliveries finished))))))

(deftest ^{:stratum 2} test-a-record-that-is-new-since-is-published
  (testing "the source has one more record → it is sent with the open one, and has an outcome"
    (let [[finished given] (go-on @left-open allow-partial checked-stages (conj records {:id "e"}) {})]
      (is (= [["c" "e"]] given))
      (is (= {"Publish" :delivered} (get (column :record/deliveries finished) "e"))))))

(deftest ^{:stratum 2} test-a-stage-that-overwrites-writes-everything-again
  (testing "the publish stage replaces its target → every accepted record is sent, or the target would lose them"
    (let [stages           (publishing-as {:publish-mode :overwrite})
          [finished given] (go-on @left-open allow-partial stages records {})]
      (is (= [["a" "c" "d"]] given))
      (is (= {:delivered 3} (frequencies (mapcat vals (vals (column :record/deliveries finished))))))))
  (testing "the stage says nothing, but its sink writes a whole output each time → every accepted record is sent"
    (let [given  (atom [])
          whole  (->WholeSink given)
          result (result-after @left-open allow-partial checked-stages records whole)]
      (is (= [["a" "c" "d"]] @given))
      (is (= {:delivered 3}
             (frequencies (mapcat vals (vals (column :record/deliveries (:pipeline-run result))))))))))

(deftest ^{:stratum 2} test-datasets-hold-only-what-is-due
  (testing "a sink that reads :publish/datasets → its dataset has only the records it is asked to write"
    (let [seen    (atom nil)
          reading (reify
                    conn/Connector
                    (connect [_ _config _auth] {:connection/handle :sink :connector/status :connected})
                    (close [_ _handle] {:connector/status :closed})
                    conn/SinkConnector
                    (publish [_ _handle _schema-name records {:publish/keys [record-ids datasets]}]
                      (reset! seen [records datasets])
                      (conn/acknowledge-all record-ids)))]
      (result-after @left-open allow-partial checked-stages records reading)
      (is (= [[{:id "c"}] {"Check" [{:id "c"}]}] @seen)))))

(deftest ^{:stratum 2} test-a-run-that-cannot-be-recovered-is-refused
  (let [damaged (fn [f] (update @left-open :pipeline-run/record-outcomes f))]
    (doseq [[label earlier declared] [["another pipeline" (assoc @left-open :pipeline-run/pipeline-id (random-uuid)) allow-partial]
                                      ["another version" @left-open (assoc allow-partial :pipeline/version "2.0.0")]
                                      ["no record id" @left-open {}]
                                      ["no outcomes" (dissoc @left-open :pipeline-run/record-outcomes) allow-partial]
                                      ["an empty list of outcomes" (damaged (constantly [])) allow-partial]
                                      ["outcomes that are no list" (damaged (constantly 42)) allow-partial]
                                      ["an outcome that says nothing" (damaged (constantly [{}])) allow-partial]
                                      ["an outcome that is no map" (damaged (constantly ["a"])) allow-partial]
                                      ["two outcomes for a record" (damaged #(conj % (first %))) allow-partial]
                                      ["a delivery state that does not exist"
                                       (damaged #(assoc-in % [0 :record/deliveries "Publish"] :sent)) allow-partial]]]
      (testing (str label " → refused before any stage, so no run")
        (let [given  (atom [])
              result (result-after earlier declared checked-stages records (sink given {}))]
          (is (schema/failed? result))
          (is (nil? (:pipeline-run result)))
          (is (= [] @given)))))))

(comment
  (go-on @left-open allow-partial checked-stages records {}))
