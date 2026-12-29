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
   [ai.miniforge.pipeline-runner.messages :as msg]
   [ai.miniforge.pipeline-runner.record-fixtures
    :refer [allow-partial checked-stages fragile-pack lenient-pack quality-pack result-after run sink stage
            unreachable-sink]]
   [ai.miniforge.schema.interface :as schema]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private records
  [{:id "a"} {:id "b" :ok? false} {:id "c"} {:id "d"}])

(def ^{:stratum 0} ^:private one-rejected
  "Two records, of which the rules keep out the second."
  [{:id "a"} {:id "b" :ok? false}])

(def ^{:stratum 0} ^:private one-unanswered
  "The same two, when the second makes a fragile check or transform throw."
  [{:id "a"} {:id "b" :boom? true}])

(def ^{:stratum 0} ^:private all-delivered
  "The deliveries of `records` once every accepted one is delivered."
  {"a" {"Publish" :delivered} "b" {} "c" {"Publish" :delivered} "d" {"Publish" :delivered}})

(def ^{:stratum 0} ^:private require-complete
  "What a pipeline declares to give its records ids. It then publishes only
   when it leaves none out: the policy when it names no other."
  {:pipeline/record-id :id})

(def ^{:stratum 0} ^:private fragile-stages
  "Ingest, a check that may give no answer, and a publish."
  [(stage "Ingest" :ingest {} [])
   (stage "Check" :validate {:stage/quality-pack fragile-pack} ["Ingest"])
   (stage "Publish" :publish {} ["Check"])])

(def ^{:stratum 0} ^:private twice-checked-stages
  "Ingest, a check that keeps nothing out, one that may give no answer, and
   a publish."
  [(stage "Ingest" :ingest {} [])
   (stage "CheckA" :validate {:stage/quality-pack lenient-pack} ["Ingest"])
   (stage "CheckB" :validate {:stage/quality-pack fragile-pack} ["CheckA"])
   (stage "Publish" :publish {} ["CheckB"])])

(def ^{:stratum 0} ^:private filtered-stages
  "Ingest, a transform that drops a record with :skip?, a check and a
   publish."
  [(stage "Ingest" :ingest {} [])
   (stage "Filter" :transform {:stage/transform {:transform/type :unskipped}} ["Ingest"])
   (stage "Check" :validate {:stage/quality-pack quality-pack} ["Filter"])
   (stage "Publish" :publish {} ["Check"])])

(def ^{:stratum 0} ^:private branch-stages
  "Two branches: one publishes what it reads, the other only checks it."
  [(stage "SourceA" :ingest {} [])
   (stage "PublishA" :publish {} ["SourceA"])
   (stage "SourceB" :ingest {} [])
   (stage "CheckB" :validate {:stage/quality-pack quality-pack} ["SourceB"])])

(def ^{:stratum 0} ^:private shaped-stages
  "Ingest, a transform that fails on a record with :boom?, and a publish."
  [(stage "Ingest" :ingest {} [])
   (stage "Shape" :transform {:stage/transform {:transform/type :fragile}} ["Ingest"])
   (stage "Publish" :publish {} ["Shape"])])

(defn- ^{:stratum 0} side-checked
  "Ingest, then a publish stage with `config` and a check side by side."
  [config]
  [(stage "Ingest" :ingest {} [])
   (stage "Publish" :publish config ["Ingest"])
   (stage "Check" :validate {:stage/quality-pack quality-pack} ["Ingest"])])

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

(defn- ^{:stratum 0} rejected-at
  "The run `earlier`, as if the stage `stage-name` had made its rejections."
  [stage-name earlier]
  (let [moved #(cond-> % (:rule/ids %) (assoc :rule/stages {stage-name (:rule/ids %)}))]
    (update earlier :pipeline-run/record-outcomes (partial mapv moved))))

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

(defrecord ^{:stratum 0} ReadingSink [seen]
  conn/Connector
  (connect [_ _config _auth] {:connection/handle :sink :connector/status :connected})
  (close [_ _handle] {:connector/status :closed})

  conn/SinkConnector
  (publish [_ _handle _schema-name records {:publish/keys [record-ids datasets]}]
    (reset! seen [records datasets])
    (conn/acknowledge-all record-ids)))

(defrecord ^{:stratum 0} SilentSink []
  conn/Connector
  (connect [_ _config _auth] {:connection/handle :sink :connector/status :connected})
  (close [_ _handle] {:connector/status :closed})

  conn/SinkConnector
  (publish [_ _handle _schema-name _records _opts] nil))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private left-open
  "A run that delivered a, whose rule rejected b, and whose sink failed c and
   could not say for d."
  (delay (run allow-partial checked-stages records (sink (atom []) {"c" :failed "d" :unknown}))))

(deftest ^{:stratum 1} test-a-sink-with-nothing-due-is-not-opened
  (testing "everything open is unknown and may not be repeated → the sink that cannot be reached is never asked"
    (let [read     [{:id "a"} {:id "d"}]
          earlier  (run allow-partial checked-stages read (sink (atom []) {"d" :unknown}))
          finished (:pipeline-run (result-after earlier allow-partial checked-stages read (unreachable-sink)))]
      (is (= :partial (:pipeline-run/status finished)))
      (is (= {"a" {"Publish" :delivered} "d" {"Publish" :unknown}} (column :record/deliveries finished)))))
  (testing "the same under :require-complete → the stage fails on the unknown one that stands, and asks no sink"
    (let [read     [{:id "a"} {:id "d"}]
          earlier  (run require-complete checked-stages read (sink (atom []) {"d" :unknown}))
          finished (:pipeline-run (result-after earlier require-complete checked-stages read (unreachable-sink)))]
      (is (= [:failed :delivery] ((juxt :status :error-kind) (peek (:pipeline-run/stage-runs finished))))))))

(deftest ^{:stratum 1} test-an-overwrite-that-nothing-confirms-fails-the-run
  (testing "the stage is given no records and its sink lists no receipts → it completes, and the run fails and names it"
    (let [stages   [(stage "Ingest" :ingest {} []) (stage "Publish" :publish {:publish-mode :overwrite} ["Ingest"])]
          earlier  (run require-complete stages [{:id "a"}] (sink (atom []) {}))
          result   (result-after earlier require-complete stages [] (->SilentSink))
          finished (:pipeline-run result)]
      (is (= :completed (:status (peek (:pipeline-run/stage-runs finished)))))
      (is (= {"a" {"Publish" :unknown}} (column :record/deliveries finished)))
      (is (= (msg/t :run/deliveries-left-open {:stages "Publish"}) (:error result))))))

(deftest ^{:stratum 1} test-deliveries-that-stand-count-as-the-stage's-own
  (let [read    [{:id "a"} {:id "c"} {:id "d"}]
        earlier (run require-complete checked-stages read (sink (atom []) {"c" :failed "d" :unknown}))
        publish #(peek (:pipeline-run/stage-runs (first (go-on earlier require-complete checked-stages read %))))
        told    (juxt :status :error-kind (comp frequencies (partial map :record/delivery) :publish/deliveries))]
    (testing "the sink takes the one that is due, beside one that stays unknown → the stage fails as on its own"
      (is (= [:failed :delivery {:delivered 2 :unknown 1}] (told (publish {})))))
    (testing "the sink gives no account of the one that is due → the stage still lists the deliveries that stand"
      (is (= [:failed :receipts {:delivered 1 :unknown 2}] (told (publish {"c" :lost})))))))

(deftest ^{:stratum 1} test-a-recovery-with-nothing-published-fails
  (testing "the one earlier record was rejected and is gone → the run fails, and no sink is asked"
    (let [earlier          (run allow-partial checked-stages [{:id "b" :ok? false}] (sink (atom []) {}))
          [finished given] (go-on earlier allow-partial checked-stages [] {})]
      (is (= [:failed []] [(:pipeline-run/status finished) given]))
      (is (= {"b" :rejected} (column :record/verdict finished)))))
  (testing "the earlier run published a record beside it → :partial, though this one reads only the rejected one"
    (let [earlier          (run allow-partial checked-stages one-rejected (sink (atom []) {}))
          [finished given] (go-on earlier allow-partial checked-stages (rest one-rejected) {})]
      (is (= [:partial []] [(:pipeline-run/status finished) given]))
      (is (= {"a" {"Publish" :delivered} "b" {}} (column :record/deliveries finished))))))

(deftest ^{:stratum 1} test-a-rejection-holds-until-its-record-is-read-again
  (let [earlier (run require-complete checked-stages one-rejected (sink (atom []) {}))]
    (testing "the rejected record is gone from the source → still nothing is published, and the run fails"
      (let [[finished given] (go-on earlier require-complete checked-stages [{:id "a"}] {})]
        (is (= :failed (:pipeline-run/status finished)))
        (is (= [] given))
        (is (= {"a" :accepted "b" :rejected} (column :record/verdict finished)))))
    (testing "the source has it corrected → both are published"
      (let [[finished given] (go-on earlier require-complete checked-stages [{:id "a"} {:id "b"}] {})]
        (is (= [:completed [["a" "b"]]] [(:pipeline-run/status finished) given]))))
    (testing "it was rejected beside a publish stage that was given it → that stage is not held back"
      (let [stages  (side-checked {})
            earlier (run allow-partial stages one-rejected (sink (atom []) {"a" :failed}))]
        (is (= [["a"]] (second (go-on earlier require-complete stages [{:id "a"}] {}))))))))

(deftest ^{:stratum 1} test-a-rejection-outlives-a-check-that-fails
  (testing "the record is read again but its check fails, then it is gone → its rejection holds, and nothing is sent"
    (let [earlier       (run require-complete fragile-stages one-rejected (sink (atom []) {}))
          [again _]     (go-on earlier require-complete fragile-stages one-unanswered {})
          [third given] (go-on again require-complete fragile-stages [{:id "a"}] {})]
      (is (= {"a" :failed "b" :failed} (column :record/processing again)))
      (is (= [{"a" :unchecked "b" :rejected} {"a" nil "b" [:must-be-ok]}]
             [(column :record/verdict again) (column :rule/ids again)]))
      (is (= [:failed []] [(:pipeline-run/status third) given]))
      (is (= {"a" :accepted "b" :rejected} (column :record/verdict third)))))
  (testing "the second of two checks rejected it, then gives no answer while the first accepts it → the same"
    (let [earlier       (run require-complete twice-checked-stages one-rejected (sink (atom []) {}))
          [again _]     (go-on earlier require-complete twice-checked-stages one-unanswered {})
          [third given] (go-on again require-complete twice-checked-stages [{:id "a"}] {})]
      (is (= {"CheckB" [:must-be-ok]} (get (column :rule/stages again) "b")))
      (is (= [:failed []] [(:pipeline-run/status third) given]))
      (is (= {"a" :accepted "b" :rejected} (column :record/verdict third)))))
  (testing "the stage that rejected the record is not in this run, as a spawned one may not be → its rejection holds"
    (let [earlier          (run require-complete checked-stages one-rejected (sink (atom []) {}))
          gone             (rejected-at "Page 1" earlier)
          [finished given] (go-on gone require-complete checked-stages [{:id "a"}] {})]
      (is (= [:failed []] [(:pipeline-run/status finished) given]))))
  (testing "its record is read again where some may be left out → the sink gets the others only, and it stays rejected"
    (let [gone     (rejected-at "Page 1" (run require-complete checked-stages one-rejected (sink (atom []) {})))
          seen     (atom nil)
          read     [{:id "a"} {:id "b"}]
          finished (:pipeline-run (result-after gone allow-partial checked-stages read (->ReadingSink seen)))]
      (is (= [[{:id "a"}] {"Check" [{:id "a"}]}] @seen))
      (is (= [:partial :rejected] [(:pipeline-run/status finished) (get (column :record/verdict finished) "b")])))))

(deftest ^{:stratum 1} test-a-rejection-holds-while-its-check-does-not-see-the-record
  (testing "a transform drops the record before its check reads it again → its rejection holds, and nothing is sent"
    (let [earlier          (run require-complete filtered-stages one-rejected (sink (atom []) {}))
          read             [{:id "a"} {:id "b" :skip? true}]
          [finished given] (go-on earlier require-complete filtered-stages read {})]
      (is (= [:failed []] [(:pipeline-run/status finished) given]))
      (is (= {"a" :accepted "b" :rejected} (column :record/verdict finished))))))

(deftest ^{:stratum 1} test-a-rejection-holds-back-only-the-stages-after-its-rule
  (testing "a rule on a branch of its own rejected a record that is gone → the other branch's publish stage retries"
    (let [read-a           {"SourceA" [{:id "a1"} {:id "a2"}]}
          read-both        (assoc read-a "SourceB" [{:id "b1" :ok? false}])
          earlier          (run allow-partial branch-stages read-both (sink (atom []) {"a1" :failed}))
          [finished given] (go-on earlier require-complete branch-stages (assoc read-a "SourceB" []) {})]
      (is (= [:completed [["a1"]]] [(:pipeline-run/status finished) given]))
      (is (= :rejected (get (column :record/verdict finished) "b1"))))))

(deftest ^{:stratum 1} test-a-record-no-stage-finished-holds-a-recovery-open
  (testing "a transform failed on the record, which the source no longer returns → the recovery does not complete"
    (let [earlier (run allow-partial shaped-stages one-unanswered (sink (atom []) {}))]
      (doseq [[declared status] [[require-complete :failed] [allow-partial :partial]]]
        (let [[finished given] (go-on earlier declared shaped-stages [{:id "a"}] {})]
          (is (= [status [["a"]]] [(:pipeline-run/status finished) given]))
          (is (= {"a" :processed "b" :failed} (column :record/processing finished))))))))

(deftest ^{:stratum 1} test-a-complete-policy-completes-only-when-all-are-delivered
  (let [read    [{:id "a"} {:id "c"}]
        earlier (run require-complete checked-stages read (sink (atom []) {"c" :failed}))]
    (testing "the one failed delivery succeeds → :completed"
      (let [[finished given] (go-on earlier require-complete checked-stages read {})]
        (is (= [:completed [["c"]]] [(:pipeline-run/status finished) given]))))
    (testing "the record that failed is no longer read → it is still accounted for, and the run fails"
      (let [[finished given] (go-on earlier require-complete checked-stages [{:id "a"}] {})]
        (is (= [] given))
        (is (= :failed (:pipeline-run/status finished)))
        (is (= {"a" {"Publish" :delivered} "c" {"Publish" :failed}} (column :record/deliveries finished)))))))

(deftest ^{:stratum 1} test-a-publish-stage-that-is-not-spawned-again
  (testing "its record failed and is gone from the source, so nothing spawns the stage → the run fails and names it"
    (doseq [declared [require-complete allow-partial]]
      (let [stages  [(stage "Ingest" :ingest {:stage/spawn-fn :one-child :child/name "Archive"} [])]
            earlier (run declared stages [{:id "a"}] (sink (atom []) {"a" :failed}))
            result  (result-after earlier declared stages [] (sink (atom []) {}))]
        (is (schema/failed? result))
        (is (str/includes? (:error result) "Archive"))
        (is (= [:failed {"a" {"Archive" :failed}}]
               ((juxt :pipeline-run/status (partial column :record/deliveries)) (:pipeline-run result))))
        (is (= :completed (:pipeline-run/status (first (go-on earlier declared stages [{:id "a"}] {}))))))))
  (testing "a rule kept b from it, and the source is empty now → a run that must be complete fails and names it"
    (let [spawns  {:stage/quality-pack quality-pack :stage/spawn-fn :one-child :child/name "Archive"}
          stages  [(stage "Ingest" :ingest {} []) (stage "Check" :validate spawns ["Ingest"])]
          earlier (run allow-partial stages one-rejected (sink (atom []) {}))]
      (is (= {"a" {"Archive" :delivered} "b" {}} (column :record/deliveries earlier)))
      (is (str/includes? (:error (result-after earlier require-complete stages [] (sink (atom []) {}))) "Archive"))
      (is (= :partial (:pipeline-run/status (first (go-on earlier allow-partial stages [] {}))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-only-open-deliveries-are-sent-again
  (testing "one record delivered, one rejected, one failed, one unknown → only the failed one is sent; the rest stand"
    (let [[finished given] (go-on @left-open allow-partial checked-stages records {})]
      (is (= [["c"]] given))
      (is (= :partial (:pipeline-run/status finished)))
      (is (= (:pipeline-run/id @left-open) (:pipeline-run/recovers finished)))
      (is (= (assoc all-delivered "d" {"Publish" :unknown}) (column :record/deliveries finished)))
      (is (= (column :record/verdict @left-open) (column :record/verdict finished)))))
  (testing "a stage that says a repeat does no harm → the unknown one is sent too"
    (let [[finished given] (go-on @left-open allow-partial (publishing-as {:publish/repeatable? true}) records {})]
      (is (= [["c" "d"]] given))
      (is (= all-delivered (column :record/deliveries finished))))))

(deftest ^{:stratum 2} test-a-recovery-can-be-recovered
  (testing "the sink fails the same record again, then takes it → sent once each time, and the confirmed one never"
    (let [[again given-1] (go-on @left-open allow-partial checked-stages records {"c" :failed})
          [last given-2]  (go-on again allow-partial checked-stages records {})]
      (is (= [[["c"]] [["c"]]] [given-1 given-2]))
      (is (= :failed (get-in (column :record/deliveries again) ["c" "Publish"])))
      (is (= :delivered (get-in (column :record/deliveries last) ["c" "Publish"])))
      (is (= :delivered (get-in (column :record/deliveries last) ["a" "Publish"]))))))

(deftest ^{:stratum 2} test-earlier-deliveries-outlive-a-recovery-that-fails
  (testing "the sink cannot be reached this time → the run fails, and what the earlier run delivered stays delivered"
    (let [finished (:pipeline-run (result-after @left-open allow-partial checked-stages records (unreachable-sink)))]
      (is (= :failed (:pipeline-run/status finished)))
      (is (= (column :record/deliveries @left-open) (column :record/deliveries finished))))))

(deftest ^{:stratum 2} test-a-rejected-record-that-is-gone-is-still-accounted-for
  (testing "the source no longer returns the record a rule rejected → its outcome stays, and the run is :partial"
    (let [read-now          (into [] (remove (comp #{"b"} :id)) records)
          [finished _given] (go-on @left-open allow-partial checked-stages read-now {})]
      (is (= :partial (:pipeline-run/status finished)))
      (is (= (column :record/verdict @left-open) (column :record/verdict finished)))))
  (testing "its only delivery was to a target that is now written again without it → no outcome"
    (let [stages            (publishing-as {:publish-mode :overwrite})
          [finished _given] (go-on @left-open allow-partial stages (pop records) {})]
      (is (= #{"a" "b" "c"} (set (keys (column :record/verdict finished)))))))
  (testing "a rule on another branch had rejected it → the rejection stays, and the run is :partial"
    (let [stages            (side-checked {:publish-mode :overwrite})
          earlier           (run allow-partial stages one-rejected (sink (atom []) {}))
          [finished _given] (go-on earlier allow-partial stages [{:id "a"}] {})
          last-outcome      (peek (:pipeline-run/record-outcomes finished))]
      (is (= :partial (:pipeline-run/status finished)))
      (is (= ["b" :rejected {}] ((juxt :record/id :record/verdict :record/deliveries) last-outcome))))))

(deftest ^{:stratum 2} test-a-target-that-was-not-written-again-keeps-what-it-had
  (testing "the stage overwrites its target but its sink cannot be reached → what the earlier run delivered stays"
    (let [stages   (publishing-as {:publish-mode :overwrite})
          finished (:pipeline-run (result-after @left-open allow-partial stages (pop records) (unreachable-sink)))]
      (is (= :failed (:pipeline-run/status finished)))
      (is (= (column :record/deliveries @left-open) (column :record/deliveries finished)))))
  (testing "a rejected record stops the stage before it calls its sink → the same"
    (let [stages       (publishing-as {:publish-mode :overwrite})
          [finished _] (go-on @left-open require-complete stages records {})]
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
      (is (= all-delivered (column :record/deliveries finished)))))
  (testing "its sink, not the stage, says it writes a whole output each time → every accepted record is sent"
    (let [given  (atom [])
          result (result-after @left-open allow-partial checked-stages records (->WholeSink given))]
      (is (= [["a" "c" "d"]] @given))
      (is (= all-delivered (column :record/deliveries (:pipeline-run result)))))))

(deftest ^{:stratum 2} test-datasets-hold-only-what-is-due
  (testing "a sink that reads :publish/datasets → its dataset has only the records it is asked to write"
    (let [seen (atom nil)]
      (result-after @left-open allow-partial checked-stages records (->ReadingSink seen))
      (is (= [[{:id "c"}] {"Check" [{:id "c"}]}] @seen)))))

(deftest ^{:stratum 2} test-a-run-that-cannot-be-recovered-is-refused
  (let [damaged (fn [f] (update @left-open :pipeline-run/record-outcomes f))
        another (assoc @left-open :pipeline-run/pipeline-id (random-uuid))]
    (doseq [[label earlier declared]
            [["another pipeline" another allow-partial]
             ["another version" @left-open (assoc allow-partial :pipeline/version "2.0.0")]
             ["no record id" @left-open {}]
             ["no outcomes" (dissoc @left-open :pipeline-run/record-outcomes) allow-partial]
             ["an empty list of outcomes" (damaged (constantly [])) allow-partial]
             ["outcomes that are no list" (damaged (constantly :none)) allow-partial]
             ["an outcome that says nothing" (damaged (constantly [{}])) allow-partial]
             ["an outcome that is no map" (damaged (constantly ["a"])) allow-partial]
             ["two outcomes for a record" (damaged #(conj % (first %))) allow-partial]
             ["a rejection that names no stage" (damaged #(update % 1 dissoc :rule/stages)) allow-partial]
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
