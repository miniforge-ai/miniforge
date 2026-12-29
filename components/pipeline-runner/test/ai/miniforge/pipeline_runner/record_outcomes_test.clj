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
(ns ai.miniforge.pipeline-runner.record-outcomes-test
  "A run says what became of every record it took in: how far processing got,
   what the quality rules said and what each publish stage did with it."
  (:require
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.pipeline-runner.interface :as runner]
   [ai.miniforge.pipeline-runner.record-fixtures
    :refer [allow-partial checked-stages quality-pack run sink stage unreachable-sink]]
   [ai.miniforge.pipeline-runner.record-outcomes :refer [outcomes?]]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} column
  "The value of `k` in each outcome, by record id."
  [k outcomes]
  (into {} (map (juxt :record/id k)) outcomes))

(defn- ^{:stratum 0} sink-answering
  "A sink that answers with `statuses`, for a test that does not ask what it
   was given."
  [statuses]
  (sink (atom []) statuses))

(defn- ^{:stratum 0} cancelled-once-ingested
  "The context of a run that is cancelled as soon as its Ingest stage has
   completed: that stage's spawn fn, which spawns nothing, sets the flag."
  []
  (let [ingested (atom false)]
    {:cancelled? #(deref ingested)
     :spawn-fns  {:ingested (fn [_records _config] (reset! ingested true) [])}}))

(defn- ^{:stratum 0} spawning
  "Stages whose ingest stage spawns one stage of `family` named `child-name`,
   beside a validate stage Check and a publish stage Publish."
  [child-name family]
  [(stage "Ingest" :ingest {:stage/spawn-fn :one-child :child/name child-name :child/family family} [])
   (stage "Check" :validate {:stage/pass-through? true} ["Ingest"])
   (stage "Publish" :publish {} ["Check"])])

(deftest ^{:stratum 0} test-outcomes-from-a-file-are-checked
  (let [outcome  {:record/id "a" :record/processing :processed :record/verdict :accepted
                  :record/deliveries {"Publish" :delivered}}
        rejected (assoc outcome :record/id "r" :record/verdict :rejected :rule/ids [:must-be-ok]
                        :rule/stages {"Check" [:must-be-ok]})]
    (is (true? (outcomes? [outcome rejected])))
    (doseq [[why damaged] [["not a list"                  outcome]
                           ["a record twice"              [outcome outcome]]
                           ["a blank id"                  [(assoc outcome :record/id " ")]]
                           ["a rejection by no stage"     [(dissoc rejected :rule/stages)]]
                           ["a rejection by no rule"      [(dissoc rejected :rule/ids)]]
                           ["a rejection with nothing"    [(assoc rejected :rule/ids [] :rule/stages {})]]
                           ["stages without rules"        [(assoc rejected :rule/stages ["Check"])]]
                           ["a stage with no rule"        [(assoc-in rejected [:rule/stages "Side"] [])]]
                           ["a stage known by no name"    [(assoc rejected :rule/stages {:check [:must-be-ok]})]]
                           ["a stage with another rule"   [(assoc rejected :rule/stages {"Check" [:another]})]]
                           ["a rule more than the stages" [(update rejected :rule/ids conj :must-be-ok)]]
                           ["rules that are no list"      [(assoc rejected :rule/ids #{:must-be-ok})]]
                           ["rules without a rejection"   [(assoc outcome :rule/ids [:must-be-ok])]]
                           ["stages without a rejection"  [(assoc outcome :rule/stages {"Check" [:must-be-ok]})]]
                           ["an unknown delivery"         [(assoc outcome :record/deliveries {"Publish" :sent})]]
                           ["a stage that is no name"     [(assoc outcome :record/deliveries {:publish :delivered})]]]]
      (is (false? (outcomes? damaged)) why))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-stages-that-never-started-leave-records-pending
  (testing "a stage fails before another that has the same records starts → they are failed for one and not attempted for the other"
    (let [stages   [(stage "Ingest" :ingest {} [])
                    (stage "First" :publish {} ["Ingest"])
                    (stage "Second" :publish {} ["Ingest"])]
          outcomes (:pipeline-run/record-outcomes (run {:pipeline/record-id :id} stages [{:id "a"}] (sink-answering {"a" :failed})))]
      (is (= [:failed :not-attempted]
             (sort (vals (:record/deliveries (first outcomes)))))))))

(deftest ^{:stratum 1} test-records-a-stage-never-took-up-are-pending
  (let [pending {:record/processing :pending :record/verdict :unchecked :record/deliveries {}}]
    (testing "the run is cancelled after its ingest stage → the records its check never took up are pending"
      (let [stages   (assoc-in checked-stages [0 :stage/config :stage/spawn-fn] :ingested)
            finished (run {:pipeline/record-id :id} stages [{:id "a"} {:id "b"}] (sink-answering {})
                          (cancelled-once-ingested))]
        (is (= :cancelled (:pipeline-run/status finished)))
        (is (= [(assoc pending :record/id "a") (assoc pending :record/id "b")]
               (:pipeline-run/record-outcomes finished)))))
    (testing "another ingest stage fails before the check that would take a record starts → the record is pending"
      (let [stages   [(stage "Ingest" :ingest {} [])
                      (stage "More" :ingest {} ["Ingest"])
                      (stage "Check" :validate {:stage/quality-pack quality-pack} ["Ingest" "More"])]
            finished (run {:pipeline/record-id :id} stages {"Ingest" [{:id "a"}] "More" [{:other "no id"}]}
                          (sink-answering {}))]
        (is (= :failed (:pipeline-run/status finished)))
        (is (= [(assoc pending :record/id "a")] (:pipeline-run/record-outcomes finished)))))))

(deftest ^{:stratum 1} test-a-spawned-publish-stage-has-its-own-name
  (let [finished #(run {:pipeline/record-id :id} (spawning %1 %2) [{:id "a"}] (sink-answering {}))]
    (testing "a stage spawns a publish stage named as another → it fails, since one name would stand for two deliveries"
      (let [{:pipeline-run/keys [status stage-runs]} (finished "Publish" :publish)]
        (is (= :failed status))
        (is (= ["Ingest"] (map :stage/name stage-runs)))
        (is (str/includes? (:error-message (first stage-runs)) "publish stage named Publish"))))
    (testing "or a validate stage named as another → it fails, since one name would stand for two rejections"
      (let [{:pipeline-run/keys [status stage-runs]} (finished "Check" :validate)]
        (is (= [:failed ["Ingest"]] [status (map :stage/name stage-runs)]))
        (is (str/includes? (:error-message (first stage-runs)) "validate stage named Check"))))
    (testing "but the name of a stage of another family is free"
      (is (= :completed (:pipeline-run/status (finished "Check" :publish)))))
    (testing "with a name of its own → both deliveries are listed"
      (is (= [{"Publish" :delivered "Archive" :delivered}]
             (map :record/deliveries (:pipeline-run/record-outcomes (finished "Archive" :publish))))))))

(deftest ^{:stratum 1} test-an-ingest-stage-uses-up-no-record
  (testing "an ingest stage waits for another and reads other records → the first one's records are not consumed by it, nor failed with it"
    (doseq [[more state] [[[{:id "b"}] :processed] [[{:other "no id"}] :failed]]]
      (let [stages   [(stage "Ingest" :ingest {} []) (stage "More" :ingest {} ["Ingest"])]
            finished (run {:pipeline/record-id :id} stages {"Ingest" [{:id "a"}] "More" more} (sink-answering {}))]
        (is (= ({:processed :completed :failed :failed} state) (:pipeline-run/status finished)))
        (is (= :processed (get (column :record/processing (:pipeline-run/record-outcomes finished)) "a")))))))

(deftest ^{:stratum 1} test-records-read-before-spawning-failed-are-accounted-for
  (testing "an ingest stage reads two records and its spawn function throws → both failed, and no publish was attempted"
    (let [stages   [(stage "Ingest" :ingest {:stage/spawn-fn :failing} [])
                    (stage "Publish" :publish {} ["Ingest"])]
          finished (run {:pipeline/record-id :id} stages [{:id "a"} {:id "b"}] (sink-answering {}))
          outcomes (:pipeline-run/record-outcomes finished)]
      (is (= :failed (:pipeline-run/status finished)))
      (is (= {"a" :failed "b" :failed} (column :record/processing outcomes)))
      (is (= {"a" {"Publish" :not-attempted} "b" {"Publish" :not-attempted}} (column :record/deliveries outcomes))))))

(deftest ^{:stratum 1} test-records-read-beside-one-without-an-id-are-accounted-for
  (testing "an ingest stage reads a record with an id and one without → it fails, and the first one is listed as failed"
    (let [stages   [(stage "Ingest" :ingest {} []) (stage "Publish" :publish {} ["Ingest"])]
          finished (run {:pipeline/record-id :id} stages [{:id "a"} {:other "no id"}] (sink-answering {}))]
      (is (= :failed (:pipeline-run/status finished)))
      (is (= [{:record/id         "a"
               :record/processing :failed
               :record/verdict    :unchecked
               :record/deliveries {"Publish" :not-attempted}}]
             (:pipeline-run/record-outcomes finished))))))

(deftest ^{:stratum 1} test-records-a-transform-adds-up
  (let [ingest  (stage "Ingest" :ingest {} [])
        sum     (stage "Sum" :aggregate {:stage/transform {:transform/type :summed}} ["Ingest"])
        records [{:id "a"} {:id "b"}]]
    (testing "an aggregate makes one record of two → the two are consumed and the new one is delivered"
      (let [stages   [ingest sum (stage "Publish" :publish {} ["Sum"])]
            outcomes (:pipeline-run/record-outcomes (run {:pipeline/record-id :id} stages records (sink-answering {})))]
        (is (= {"a" :consumed "b" :consumed "sum" :processed} (column :record/processing outcomes)))
        (is (= {"a" {} "b" {} "sum" {"Publish" :delivered}} (column :record/deliveries outcomes)))))
    (testing "the two are published beside the aggregate → processed, since they were delivered themselves"
      (let [stages   [ingest sum (stage "Publish" :publish {} ["Ingest"])]
            outcomes (:pipeline-run/record-outcomes (run {:pipeline/record-id :id} stages records (sink-answering {})))]
        (is (= {"a" :processed "b" :processed "sum" :processed} (column :record/processing outcomes)))))))

(deftest ^{:stratum 1} test-every-record-has-one-outcome
  (testing "one record rejected and the sink answering three ways → each record's own outcome, in order"
    (let [records  [{:id "a"} {:id "b" :ok? false} {:id "c"} {:id "d"}]
          outcomes (:pipeline-run/record-outcomes
                    (run allow-partial checked-stages records (sink-answering {"c" :failed "d" :unknown})))]
      (is (= [{:record/id "a" :record/processing :processed :record/verdict :accepted
               :record/deliveries {"Publish" :delivered}}
              {:record/id "b" :record/processing :processed :record/verdict :rejected
               :rule/ids [:must-be-ok] :rule/stages {"Check" [:must-be-ok]} :record/deliveries {}}
              {:record/id "c" :record/processing :processed :record/verdict :accepted
               :record/deliveries {"Publish" :failed}}
              {:record/id "d" :record/processing :processed :record/verdict :accepted
               :record/deliveries {"Publish" :unknown}}]
             outcomes))
      (is (true? (outcomes? outcomes)) "and they pass the check that outcomes from a file get"))))

(deftest ^{:stratum 1} test-an-outcome-says-what-the-sink-said-went-wrong
  (testing "the sink refuses one of two records with a reason → that record's outcome has it, the other has none"
    (let [answer   (conn/publish-result [(conn/receipt "a" :acknowledged)
                                         (conn/receipt "b" :failed "quota exceeded")])
          refusing (reify
                     conn/Connector
                     (connect [_ _config _auth] {:connection/handle :sink :connector/status :connected})
                     (close [_ _handle] {:connector/status :closed})
                     conn/SinkConnector
                     (publish [_ _handle _schema-name _records _opts] answer))
          outcomes (:pipeline-run/record-outcomes
                    (run allow-partial checked-stages [{:id "a"} {:id "b"}] refusing))]
      (is (= {"a" nil "b" {"Publish" "quota exceeded"}} (column :delivery/errors outcomes))))))

(deftest ^{:stratum 1} test-counts-add-up-the-outcomes
  (testing "one record rejected, one delivered, one failed and one unknown → a total of each, and no entry for what did not happen"
    (let [records  [{:id "a"} {:id "b" :ok? false} {:id "c"} {:id "d"}]
          finished (run allow-partial checked-stages records (sink-answering {"c" :failed "d" :unknown}))]
      (is (= {:records/total         4
              :records/by-processing {:processed 4}
              :records/by-verdict    {:accepted 3 :rejected 1}
              :records/by-delivery   {"Publish" {:delivered 1 :failed 1 :unknown 1}}}
             (runner/record-counts (:pipeline-run/record-outcomes finished)))))))

(deftest ^{:stratum 1} test-a-stage-that-fails-leaves-its-records-accounted-for
  (testing "a transform fails → its record failed, the stages after it never had the record"
    (let [stages   [(stage "Ingest" :ingest {} [])
                    (stage "Clean" :transform {:stage/transform {:transform/type :failing}} ["Ingest"])
                    (stage "Publish" :publish {} ["Clean"])]
          finished (run {:pipeline/record-id :id} stages [{:id "a"}] (sink-answering {}))]
      (is (= :failed (:pipeline-run/status finished)))
      (is (= [{:record/id "a" :record/processing :failed :record/verdict :unchecked :record/deliveries {}}]
             (:pipeline-run/record-outcomes finished)))))
  (testing "the sink cannot be reached → no delivery was attempted, not an unknown one"
    (let [outcomes (:pipeline-run/record-outcomes
                    (run allow-partial checked-stages [{:id "a"} {:id "b" :ok? false}] (unreachable-sink)))]
      (is (= {"a" {"Publish" :not-attempted} "b" {}} (column :record/deliveries outcomes)))
      (is (= {"a" :accepted "b" :rejected} (column :record/verdict outcomes))))))

(deftest ^{:stratum 1} test-a-pipeline-without-a-record-id-reports-no-outcomes
  (testing "no :pipeline/record-id → the run has no outcomes, since a position names no record beyond its stage"
    (is (not (contains? (run {} checked-stages [{:id "a"}] (sink-answering {})) :pipeline-run/record-outcomes)))))

(comment
  ((:cancelled? (cancelled-once-ingested))))
