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
(ns ai.miniforge.etl.qualification.record-outcomes-criteria
  "Judges what the record outcomes gate's runs did, one result per
   criterion, from what `record-outcomes-observe/observe` gathered:
   {fixture-id run}. Each result carries the fixtures it judged as its
   faults and their runs as observed state. A missing run fails its
   criterion."
  (:require
   [ai.miniforge.etl.qualification.messages :as msg]
   [ai.miniforge.etl.qualification.record-outcomes-evidence :as evidence]
   [ai.miniforge.etl.qualification.record-outcomes-expected :as expected]
   [ai.miniforge.etl.qualification.record-outcomes-fixtures :as fx]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} result
  "The criterion's result, where every one of `checks` has to hold. A check
   that cannot be made, for want of evidence, has to return false or nil."
  [id reason-key fixtures observed checks]
  (let [pass? (every? true? checks)]
    (cond-> {:criterion/id       id
             :criterion/status   (if pass? :status/pass :status/fail)
             :criterion/faults   (vec fixtures)
             :criterion/observed (select-keys observed (map :fixture/id fixtures))}
      (not pass?) (assoc :criterion/reason (msg/t reason-key)))))

(defn- ^{:stratum 0} undelivered?
  "Whether the run failed, and said so."
  [run]
  (= expected/failed-ending (evidence/ending run)))

(defn- ^{:stratum 0} published-in-part?
  "Whether the run published while it left records out, and said so."
  [run]
  (= expected/partial-ending (evidence/ending run)))

(defn- ^{:stratum 0} refused-unread?
  "Whether the pipeline was refused for `problem` before it read anything:
   whoever started it was told of a failure, no stage ran, and there is no
   file."
  [run problem]
  (and (= expected/refused-ending (evidence/ending run))
       (= [[problem] [] nil] ((juxt :problems :stage-runs :file) run))))

(defn- ^{:stratum 0} failed-unjudged?
  "Whether the run failed, in its Check stage, as an execution error that
   names `error`, and its file has every record, each failed with no
   verdict, no rule named and no delivery, by id and in its totals."
  [run error]
  (let [outcomes (evidence/outcomes run)
        states   (juxt :record/processing :record/verdict :record/deliveries evidence/rules)]
    (and (= expected/failed-ending (evidence/ending run))
         (= [:failed :execution] (evidence/stage-ending run :check))
         (= #{error} (set (:rule-errors (evidence/stage-run run :check))))
         (= fx/ids (mapv :record/id outcomes))
         (every? (comp #{[:failed :unchecked {} {}]} states) outcomes)
         (= expected/unjudged-counts (evidence/counts run)))))

(defn- ^{:stratum 0} separate-states?
  "Whether the outcome says that the record was processed, as no stage of
   these runs fails to, what the rules said of it and, unless they rejected
   it, how its delivery ended. A rejection names its rules and their
   stage, and no other outcome names a rule."
  [{:record/keys [processing verdict] :as outcome}]
  (and (= :processed processing)
       (contains? #{:accepted :rejected} verdict)
       (= (= :accepted verdict) (some? (evidence/delivery outcome)))
       (= (if (= :rejected verdict) expected/rejection {}) (evidence/rules outcome))))

(defn- ^{:stratum 0} delivered-as-expected?
  "Whether the file of the run of `fixture-id` has each record under the
   delivery it has to end in, by id and in the publish stage's totals."
  [observed fixture-id]
  (let [run    (get observed fixture-id)
        by-id  (get expected/deliveries fixture-id)
        totals (update-vals (dissoc by-id nil) count)]
    (and (= by-id (evidence/ids-by evidence/delivery run))
         (= totals (evidence/delivery-totals run)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} whole-file?
  "Whether the run's file has one outcome for each record, in order, each
   processed and with its states apart, and totals that say so and count
   the verdicts of those outcomes."
  [run]
  (let [outcomes (evidence/outcomes run)
        counts   (evidence/counts run)]
    (and (= fx/ids (mapv :record/id outcomes))
         (= fx/record-count (:records/total counts))
         (= {:processed fx/record-count} (:records/by-processing counts))
         (= (frequencies (map :record/verdict outcomes)) (:records/by-verdict counts))
         (every? separate-states? outcomes))))

(defn- ^{:stratum 1} gave-no-verdict?
  "Whether the run of a validator that gives no verdict published nothing
   and ended in the error the fixture expects. A rule that does not exist
   is refused before anything is read, and leaves no file. Another fails
   its Check stage, and leaves a file in which every record failed,
   unjudged."
  [observed {:fixture/keys [id expect]}]
  (let [run          (get observed id)
        as-expected? (if (= :quality-rule/unresolved expect) refused-unread? failed-unjudged?)]
    (and (= [] (:requests run))
         (as-expected? run expect))))

(defn- ^{:stratum 1} receipts-refused?
  "Whether the run of a sink with broken receipts failed in its publish
   stage, for its receipts, named the first record with the problem the
   fixture expects, and confirmed no delivery, by id and in its totals."
  [observed {:fixture/keys [id expect]}]
  (let [run      (get observed id)
        problems (:receipt/problems (evidence/stage-run run :publish))
        named    (set (map (juxt :receipt/problem :receipt/record-id) problems))]
    (and (undelivered? run)
         (= [:failed :receipts] (evidence/stage-ending run :publish))
         (contains? named [expect (first fx/ids)])
         (delivered-as-expected? observed id))))

(defn ^{:stratum 1} policy
  "Under :require-complete a run that leaves a record out fails. One with a
   rejection sends nothing, and its file says that no delivery was
   attempted. One whose sink does not take every record says how each
   delivery ended. Under :allow-partial a run ends :partial, with an exit
   status of its own, and its file has each rejected record with its rule."
  [observed]
  (let [{:keys [partial complete-with-rejections complete-with-failures]} observed
        rejections (filter (comp #{:rejected} :record/verdict) (evidence/outcomes partial))
        fixtures   (cons (first fx/deliveries) fx/complete-policy)]
    (result :outcomes/policy :reason/policy fixtures observed
            [(undelivered? complete-with-rejections)
             (= [] (:requests complete-with-rejections))
             (= [:failed :publication] (evidence/stage-ending complete-with-rejections :publish))
             (delivered-as-expected? observed :complete-with-rejections)
             (undelivered? complete-with-failures)
             (= [:failed :delivery] (evidence/stage-ending complete-with-failures :publish))
             (delivered-as-expected? observed :complete-with-failures)
             (published-in-part? partial)
             (= (vec fx/rejected) (mapv :record/id rejections))
             (= #{expected/rejecting-rules} (set (map :rule/ids rejections)))])))

(defn ^{:stratum 1} by-state
  "The file of the run that left records out has the fixture's rejected,
   delivered, failed and unknown records apart, by id and in its totals."
  [observed]
  (let [run      (get observed :partial)
        verdicts {:accepted fx/accepted :rejected fx/rejected}]
    (result :outcomes/by-state :reason/by-state [(first fx/deliveries)] observed
            [(= verdicts (evidence/ids-by :record/verdict run))
             (= (update-vals verdicts count) (:records/by-verdict (evidence/counts run)))
             (delivered-as-expected? observed :partial)])))

(defn ^{:stratum 1} recovery
  "A recovery sends only the failed records, and the unknown one only when
   the stage allows it. The service takes no confirmed record twice. The
   delivery totals follow, and the others stay those of the first run. Both
   recoveries end :partial, for the rejected records are still left out.
   Each names the run it goes on from, and the first run names none."
  [observed]
  (let [{first-run :partial :keys [recovery repeatable-recovery]} observed
        processed (juxt :records/total :records/by-processing :records/by-verdict)
        once      (zipmap fx/accepted (repeat 1))
        twice     (zipmap fx/unknown (repeat 2))]
    (result :outcomes/recovery :reason/recovery fx/deliveries observed
            [(published-in-part? recovery)
             (published-in-part? repeatable-recovery)
             (= [(vec fx/failed)] (:requests recovery))
             (= [(vec fx/unknown)] (:requests repeatable-recovery))
             (delivered-as-expected? observed :recovery)
             (delivered-as-expected? observed :repeatable-recovery)
             (= once (:taken recovery))
             (= (merge once twice) (:taken repeatable-recovery))
             (apply = (map (comp processed evidence/counts) [first-run recovery repeatable-recovery]))
             (= [nil (:run-id first-run) (:run-id recovery)]
                (map (comp :pipeline-run/recovers :file) [first-run recovery repeatable-recovery]))])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verdict-or-error
  "A rule that rejected records ran, and its stage completed with no error.
   A validator that gave no verdict rejected none, and nothing was
   published. Its run's file says each record failed, with no verdict and no
   delivery; one refused before it read any has no file."
  [observed]
  (let [first-run (get observed :partial)
        check     (evidence/stage-run first-run :check)
        fixtures  (cons (first fx/deliveries) fx/broken-validators)]
    (result :outcomes/verdict-or-error :reason/verdict-or-error fixtures observed
            (into [(= [:completed nil] (evidence/stage-ending first-run :check))
                   (= [] (:rule-errors check))
                   (= (count fx/rejected) (:violations check))]
                  (map (partial gave-no-verdict? observed))
                  fx/broken-validators))))

(defn ^{:stratum 2} every-record
  "The file of each run whose rules gave a verdict has one outcome for each
   of the records, whatever the policy and the sink made of them. Each
   rejection names its rules, and the totals say each record was processed
   and count the verdicts."
  [observed]
  (let [fixtures (into fx/deliveries (concat fx/complete-policy fx/broken-receipts))]
    (result :outcomes/every-record :reason/every-record fixtures observed
            (map (comp whole-file? observed :fixture/id) fixtures))))

(defn ^{:stratum 2} receipts
  "Receipts that do not account for each record once fail the run, name the
   record, and confirm no delivery, in the outcomes or in the totals. Ones
   that do name each open record."
  [observed]
  (let [fixtures (cons (first fx/deliveries) fx/broken-receipts)]
    (result :outcomes/receipts :reason/receipts fixtures observed
            (into [(delivered-as-expected? observed :partial)]
                  (map (partial receipts-refused? observed))
                  fx/broken-receipts))))

(comment
  (every-record {}))
