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
(ns ai.miniforge.etl.qualification.record-outcomes-criteria-integration-test
  "Each criterion of the record outcomes gate passes on what the runs did,
   and fails when the evidence it judges is wrong or missing. Gathering the
   evidence runs every fixture, which takes several hundred milliseconds, so
   the test lives in this project."
  (:require
   [ai.miniforge.etl.qualification.record-outcomes-criteria :as criteria]
   [ai.miniforge.etl.qualification.record-outcomes-expected :as expected]
   [ai.miniforge.etl.qualification.record-outcomes-fixtures :as fx]
   [ai.miniforge.etl.qualification.record-outcomes-observe :as observe]
   [clojure.set :as set]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private observed (delay (observe/observe)))

(def ^{:stratum 0} ^:private judges
  [criteria/every-record criteria/by-state criteria/policy
   criteria/verdict-or-error criteria/receipts criteria/recovery])

(def ^{:stratum 0} ^:private criterion-ids
  "The ids of the gate's criteria, in the order of `judges`."
  [:outcomes/every-record :outcomes/by-state :outcomes/policy
   :outcomes/verdict-or-error :outcomes/receipts :outcomes/recovery])

(def ^{:stratum 0} ^:private outcomes-path [:file :pipeline-run/record-outcomes])

(def ^{:stratum 0} ^:private counts-path [:file :pipeline-run/record-counts])

(def ^{:stratum 0} ^:private delivery-totals-path
  [:file :pipeline-run/record-counts :records/by-delivery (:publish fx/stage-names)])

(def ^{:stratum 0} ^:private first-id (first fx/ids))

(def ^{:stratum 0} ^:private judged-fixtures
  "The fixtures whose rules gave a verdict, so that their run leaves a file of judged records."
  (into fx/deliveries (concat fx/complete-policy fx/broken-receipts)))

(def ^{:stratum 0} ^:private open-ids
  "The records the first run leaves open: the failed ones and the unknown one."
  (vec (into fx/failed fx/unknown)))

(def ^{:stratum 0} ^:private first-run-totals
  "The delivery totals of the run that leaves records out."
  (update-vals (dissoc (:partial expected/deliveries) nil) count))

(def ^{:stratum 0} ^:private all-processed {:processed fx/record-count})

(def ^{:stratum 0} ^:private all-failed {:failed fx/record-count})

(def ^{:stratum 0} ^:private all-delivered
  "Delivery totals that confirm every record."
  {:delivered fx/record-count})

(def ^{:stratum 0} ^:private accepted-delivered
  "Delivery totals that confirm every record the rule accepts."
  {:delivered (count fx/accepted)})

(defn- ^{:stratum 0} as-delivered
  "Every delivery in `outcomes` reported as delivered."
  [outcomes]
  (mapv #(update % :record/deliveries update-vals (constantly :delivered)) outcomes))

(defn- ^{:stratum 0} as-accepted [outcomes] (mapv #(assoc % :record/verdict :accepted) outcomes))

(defn- ^{:stratum 0} as-unprocessed [outcomes] (mapv #(assoc % :record/processing :failed) outcomes))

(defn- ^{:stratum 0} as-processed [outcomes] (mapv #(assoc % :record/processing :processed) outcomes))

(defn- ^{:stratum 0} as-sent
  "Every outcome in `outcomes` delivered by the publish stage."
  [outcomes]
  (mapv #(assoc-in % [:record/deliveries (:publish fx/stage-names)] :delivered) outcomes))

(defn- ^{:stratum 0} in-delivery-runs
  "`observed` with `f` applied to the totals in the file of each run that
   `fx/deliveries` names."
  [f observed]
  (reduce #(update-in %1 [%2 :file :pipeline-run/record-counts] f) observed (map :fixture/id fx/deliveries)))

(defn- ^{:stratum 0} without-rejected [outcomes]
  (into [] (remove (comp #{:rejected} :record/verdict)) outcomes))

(defn- ^{:stratum 0} counted-twice [outcomes] (conj outcomes (first outcomes)))

(defn- ^{:stratum 0} first-under-the-last-id
  "`outcomes` with the first record's outcome under the last record's id, so that their number stays."
  [outcomes]
  (into [(assoc (first outcomes) :record/id (last fx/ids))] (rest outcomes)))

(defn- ^{:stratum 0} without-verdicts [outcomes] (mapv #(dissoc % :record/verdict) outcomes))

(defn- ^{:stratum 0} without-rules [outcomes] (mapv #(dissoc % :rule/ids) outcomes))

(defn- ^{:stratum 0} without-rule-stages [outcomes] (mapv #(dissoc % :rule/stages) outcomes))

(defn- ^{:stratum 0} with-rules
  "Every outcome in `outcomes` naming the rule that rejects, as if it had rejected the record."
  [outcomes]
  (mapv #(assoc % :rule/ids expected/rejecting-rules) outcomes))

(defn- ^{:stratum 0} with-rule-stages
  "Every outcome in `outcomes` naming the stage of the rule that rejects, as if it had rejected the record."
  [outcomes]
  (mapv #(assoc % :rule/stages (:rule/stages expected/rejection)) outcomes))

(defn- ^{:stratum 0} recovering-itself
  "`file` naming its own run as the one it recovers."
  [file]
  (assoc file :pipeline-run/recovers (:pipeline-run/id file)))

(defn- ^{:stratum 0} without-first-rejected
  "`outcomes` without that of the first record the rule rejects."
  [outcomes]
  (into [] (remove (comp #{(first fx/rejected)} :record/id)) outcomes))

(defn- ^{:stratum 0} unchecked-for-rejected
  "`outcomes` with each rejection reported as a record no rule checked."
  [outcomes]
  (mapv #(cond-> % (= :rejected (:record/verdict %)) (assoc :record/verdict :unchecked)) outcomes))

(defn- ^{:stratum 0} with-rejections-unchecked
  "`file` with each rejection as a record no rule checked: in its outcomes, which name no rule, and in its totals."
  [file]
  (let [rejected? (comp #{:rejected} :record/verdict)
        unjudged  #(-> % (assoc :record/verdict :unchecked) (dissoc :rule/ids :rule/stages))]
    (-> file
        (update :pipeline-run/record-outcomes (partial mapv #(cond-> % (rejected? %) unjudged)))
        (update-in [:pipeline-run/record-counts :records/by-verdict] set/rename-keys {:rejected :unchecked}))))

(defn- ^{:stratum 0} without-deliveries [outcomes] (mapv #(assoc % :record/deliveries {}) outcomes))

(defn- ^{:stratum 0} completed [stage-runs] (mapv #(assoc % :status :completed :error-kind nil) stage-runs))

(defn- ^{:stratum 0} with-status
  "`stage-runs` with `status` as every stage's status, and nothing else changed."
  [status stage-runs]
  (mapv #(assoc % :status status) stage-runs))

(defn- ^{:stratum 0} without-error-kinds [stage-runs] (mapv #(dissoc % :error-kind) stage-runs))

(defn- ^{:stratum 0} as-execution-errors [stage-runs] (mapv #(assoc % :error-kind :execution) stage-runs))

(defn- ^{:stratum 0} with-rule-error [stage-runs] (mapv #(assoc % :rule-errors [:rule/threw]) stage-runs))

(defn- ^{:stratum 0} without-evidence [stage-runs]
  (mapv #(assoc % :rule-errors [] :violations 0 :receipt/problems []) stage-runs))

(defn- ^{:stratum 0} without-processing-totals [counts] (dissoc counts :records/by-processing))

(defn- ^{:stratum 0} without-total [counts] (dissoc counts :records/total))

(defn- ^{:stratum 0} without-verdict-totals [counts] (dissoc counts :records/by-verdict))

(defn- ^{:stratum 0} with-an-accepted-record-more [counts] (update-in counts [:records/by-verdict :accepted] inc))

(defn- ^{:stratum 0} taken-again
  "`taken` when the service has taken the first record once more."
  [taken]
  (update taken (first fx/ids) inc))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-failed-processing-totals [counts] (assoc counts :records/by-processing all-failed))

(deftest ^{:stratum 1} test-criteria-pass-on-what-the-runs-did
  (testing "the evidence as the runs left it → every criterion passes, and gives no reason"
    (doseq [judge judges]
      (let [r (judge @observed)]
        (is (= :status/pass (:criterion/status r)) (pr-str (:criterion/id r)))
        (is (nil? (:criterion/reason r)))))))

(deftest ^{:stratum 1} test-a-result-names-its-criterion-and-what-it-judged
  (testing "the evidence as the runs left it → each result has its id, the fixtures it judged and only their runs"
    (let [results (mapv #(% @observed) judges)]
      (is (= criterion-ids (mapv :criterion/id results)))
      (doseq [{faults :criterion/faults runs :criterion/observed} results]
        (is (seq faults))
        (is (= (set (map :fixture/id faults)) (set (keys runs))))))))

(deftest ^{:stratum 1} test-verdict-totals-must-count-the-verdicts
  (doseq [{:fixture/keys [id]} judged-fixtures
          [tamper label] [[without-verdict-totals "no verdict totals"]
                          [with-an-accepted-record-more "an accepted record more in the totals than in the outcomes"]]]
    (testing (str "the file of " (name id) " with " label " → the criterion fails with a reason")
      (let [r (criteria/every-record (update-in @observed (cons id counts-path) tamper))]
        (is (= :status/fail (:criterion/status r)))
        (is (string? (:criterion/reason r)))))))

(def ^{:stratum 1} ^:private wrong-evidence
  "[criterion path tamper label]: evidence that a run did the wrong thing,
   made by applying `tamper` at `path` in what the runs left."
  [[criteria/every-record (cons :partial outcomes-path) pop "a record missing"]
   [criteria/every-record (cons :recovery outcomes-path) counted-twice "a record counted twice"]
   [criteria/every-record (cons :recovery outcomes-path) first-under-the-last-id "a record under another's id"]
   [criteria/every-record [:duplicate :file] with-rejections-unchecked "rejections as unchecked, totals in step"]
   [criteria/every-record (cons :partial outcomes-path) without-verdicts "no verdicts"]
   [criteria/every-record [:repeatable-recovery] (constantly nil) "a run missing"]
   [criteria/every-record (cons :partial outcomes-path) as-unprocessed "processing failed"]
   [criteria/every-record [:complete-with-rejections :file] (constantly nil) "no file for a refused run"]
   [criteria/every-record [:complete-with-failures :file] (constantly nil) "no file for a failed delivery"]
   [criteria/every-record (cons :duplicate outcomes-path) without-rejected "rejected records missing"]
   [criteria/every-record (concat [:partial] counts-path [:records/total]) dec "a total that leaves a record out"]
   [criteria/every-record (cons :partial outcomes-path) unchecked-for-rejected "a rejection reported as unchecked"]
   [criteria/every-record (cons :partial outcomes-path) without-deliveries "accepted records without a delivery"]
   [criteria/every-record (cons :recovery outcomes-path) without-rules "a recovery's rejections without their rules"]
   [criteria/every-record (cons :malformed outcomes-path) without-rule-stages "rejections that name no stage"]
   [criteria/every-record (cons :complete-with-failures outcomes-path) with-rules "accepted records that name a rule"]
   [criteria/by-state (cons :partial outcomes-path) as-delivered "unknown reported as delivered"]
   [criteria/by-state (concat [:partial] counts-path [:records/by-verdict :rejected]) dec "totals off"]
   [criteria/by-state (cons :partial delivery-totals-path) (constantly accepted-delivered) "delivery totals off"]
   [criteria/by-state (cons :partial outcomes-path) as-accepted "a rejected record reported as accepted"]
   [criteria/policy [:partial :status] (constantly :completed) "partial reported as completed"]
   [criteria/policy [:partial :exit-code] (constantly 0) "partial exits as completed"]
   [criteria/policy (cons :partial outcomes-path) without-rules "rejections without their rules"]
   [criteria/policy (cons :partial outcomes-path) without-first-rejected "a rejection missing"]
   [criteria/policy [:complete-with-rejections :success?] (constantly true) "a refused run reported as a success"]
   [criteria/policy [:complete-with-rejections :stage-runs] (partial with-status :completed)
    "a stage refused for a rejection, completed"]
   [criteria/policy [:complete-with-rejections :stage-runs] without-error-kinds "a refusal for a rejection, of no kind"]
   [criteria/policy [:complete-with-failures :stage-runs] (partial with-status :completed)
    "a stage whose delivery failed, completed"]
   [criteria/policy [:complete-with-failures :stage-runs] without-error-kinds "a failed delivery, of no kind"]
   [criteria/policy [:complete-with-rejections :requests] (constantly [[first-id]]) "published beside a rejection"]
   [criteria/policy (cons :complete-with-rejections outcomes-path) as-delivered "a record never sent, as delivered"]
   [criteria/policy (cons :complete-with-rejections delivery-totals-path) (constantly accepted-delivered)
    "totals that confirm what was never sent"]
   [criteria/policy [:complete-with-failures :success?] (constantly true) "failed delivery completed"]
   [criteria/policy [:complete-with-failures :file :pipeline-run/status] (constantly :completed)
    "a file that calls a failed run completed"]
   [criteria/policy (cons :complete-with-failures outcomes-path) as-delivered "a failed delivery, as delivered"]
   [criteria/policy (cons :complete-with-failures delivery-totals-path) (constantly all-delivered)
    "totals that confirm a failed delivery"]
   [criteria/verdict-or-error [:partial :stage-runs] without-evidence "no violations"]
   [criteria/verdict-or-error [:partial :stage-runs] (partial with-status :failed)
    "a rule's stage that did not complete"]
   [criteria/verdict-or-error [:partial :stage-runs] with-rule-error "a rule that rejected and threw"]
   [criteria/verdict-or-error (cons :validator-timeout outcomes-path) pop "a timeout's record missing"]
   [criteria/verdict-or-error [:validator-timeout :success?] (constantly true) "a timeout reported as a success"]
   [criteria/verdict-or-error [:validator-timeout :status] (constantly :completed) "a timed-out run, as completed"]
   [criteria/verdict-or-error [:validator-parse-error :exit-code] (constantly 0) "a parse error exits as a success"]
   [criteria/verdict-or-error [:validator-timeout :file :pipeline-run/status] (constantly :completed)
    "a file that calls a timed-out run completed"]
   [criteria/verdict-or-error [:validator-parse-error :stage-runs] (partial with-status :completed)
    "a parse error's stage completed, its error kept"]
   [criteria/verdict-or-error [:validator-timeout :stage-runs] without-error-kinds
    "a timeout's stage, of no error kind"]
   [criteria/verdict-or-error [:validator-parse-error :stage-runs] without-evidence
    "a parse error's stage, no rule error"]
   [criteria/verdict-or-error (concat [:validator-timeout] counts-path [:records/total]) dec "a timeout's total off"]
   [criteria/verdict-or-error (cons :validator-parse-error counts-path) without-total "a parse error's file, no total"]
   [criteria/verdict-or-error [:validator-unavailable :success?] (constantly true) "a refused pipeline, as a success"]
   [criteria/verdict-or-error [:validator-unavailable :exit-code] (constantly 0)
    "a refused pipeline exits as a success"]
   [criteria/verdict-or-error [:validator-timeout :stage-runs] completed "timeout completed"]
   [criteria/verdict-or-error [:validator-parse-error :requests] (constantly [[first-id]]) "parse error published"]
   [criteria/verdict-or-error [:validator-timeout :file] (constantly nil) "no file for a timeout"]
   [criteria/verdict-or-error (cons :validator-parse-error outcomes-path) as-accepted "a verdict from no answer"]
   [criteria/verdict-or-error (cons :validator-timeout outcomes-path) with-rules "a timeout's records that name a rule"]
   [criteria/verdict-or-error [:partial :stage-runs] as-execution-errors "completed stages that name a kind of error"]
   [criteria/verdict-or-error (cons :validator-parse-error outcomes-path) with-rule-stages
    "a parse error's records that name a rule's stage"]
   [criteria/verdict-or-error (cons :validator-parse-error counts-path) (constantly nil) "no totals"]
   [criteria/verdict-or-error (cons :validator-timeout outcomes-path) as-processed "timeout processed"]
   [criteria/verdict-or-error (cons :validator-parse-error outcomes-path) as-sent "parse error delivered"]
   [criteria/verdict-or-error (concat [:validator-timeout] counts-path [:records/by-processing])
    (constantly all-processed) "a timeout's totals say processed"]
   [criteria/verdict-or-error (cons :validator-parse-error delivery-totals-path) (constantly all-delivered)
    "a parse error's totals say delivered"]
   [criteria/verdict-or-error [:validator-unavailable :problems] (constantly []) "unavailable rule not named"]
   [criteria/receipts [:malformed :stage-runs] without-evidence "malformed receipt not named"]
   [criteria/receipts [:contradictory :success?] (constantly true) "contradictory receipts accepted"]
   [criteria/receipts [:malformed :stage-runs] (partial with-status :completed)
    "a stage with a broken receipt, completed"]
   [criteria/receipts [:contradictory :stage-runs] without-error-kinds "broken receipts, refused as no kind of error"]
   [criteria/receipts (cons :duplicate outcomes-path) as-delivered "duplicate receipts confirm"]
   [criteria/receipts (cons :duplicate delivery-totals-path) (constantly accepted-delivered)
    "a broken receipt's totals confirm deliveries"]
   [criteria/receipts [:missing] (constantly nil) "a run missing"]
   [criteria/receipts (cons :partial outcomes-path) as-delivered "open records not named"]
   [criteria/recovery [:recovery :requests] (constantly [open-ids]) "unknown record sent again"]
   [criteria/recovery [:repeatable-recovery :taken] taken-again "confirmed record taken twice"]
   [criteria/recovery [:recovery :taken] taken-again "a confirmed record taken twice by the first recovery"]
   [criteria/recovery [:repeatable-recovery :requests] (constantly [open-ids])
    "records the first recovery delivered, sent again"]
   [criteria/recovery [:recovery :status] (constantly :completed) "a partial recovery reported as completed"]
   [criteria/recovery [:repeatable-recovery :exit-code] (constantly 0) "a partial recovery exits as completed"]
   [criteria/recovery [:recovery :file :pipeline-run/status] (constantly :completed)
    "a file that calls a partial recovery completed"]
   [criteria/recovery (concat [:recovery] counts-path [:records/total]) dec "totals changed"]
   [criteria/recovery (cons :recovery delivery-totals-path) (constantly first-run-totals)
    "the first run's delivery totals"]
   [criteria/recovery (cons :repeatable-recovery delivery-totals-path) (constantly nil) "no delivery totals"]
   [criteria/recovery [:recovery :file :pipeline-run/recovers] (constantly nil) "recovery not recorded"]
   [criteria/recovery [:partial :file] recovering-itself "a first run that names a run it recovers"]])

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-processing-totals-must-say-processed
  (doseq [[tamper label] [[without-processing-totals "no processing totals"]
                          [with-failed-processing-totals "every record failed"]]]
    (testing (str "the run and its two recoveries agree on " label " → the criterion fails with a reason")
      (let [r (criteria/every-record (in-delivery-runs tamper @observed))]
        (is (= :status/fail (:criterion/status r)))
        (is (string? (:criterion/reason r)))))))

(deftest ^{:stratum 2} test-criteria-fail-on-wrong-evidence
  (doseq [[criterion path tamper label] wrong-evidence]
    (testing (str "given " label " → that criterion fails with a reason")
      (let [r (criterion (update-in @observed (vec path) tamper))]
        (is (= :status/fail (:criterion/status r)))
        (is (string? (:criterion/reason r)))))))
