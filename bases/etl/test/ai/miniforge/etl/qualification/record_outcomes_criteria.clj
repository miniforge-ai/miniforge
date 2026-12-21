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
   criterion, from what `record-outcomes/observe` gathered: {fixture-id
   run}. Each result carries the fixtures it judged as its faults and their
   runs as observed state. A missing run fails its criterion."
  (:require
   [ai.miniforge.etl.qualification.messages :as msg]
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

(defn- ^{:stratum 0} outcomes [run]
  (get-in run [:file :pipeline-run/record-outcomes]))

(defn- ^{:stratum 0} counts [run]
  (get-in run [:file :pipeline-run/record-counts]))

(defn- ^{:stratum 0} stage-run [run stage]
  (some #(when (= (get fx/stage-names stage) (:stage/name %)) %) (:stage-runs run)))

(defn- ^{:stratum 0} delivery [{:record/keys [deliveries]}]
  (get deliveries (:publish fx/stage-names)))

(defn- ^{:stratum 0} ending
  "How the run ended: what whoever started it was told, its exit status
   included, and what its file says."
  [{:keys [success? status exit-code file]}]
  [success? status exit-code (:pipeline-run/status file)])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} undelivered?
  "Whether the run failed, and said so."
  [run]
  (= [false :failed 1 :failed] (ending run)))

(defn- ^{:stratum 1} published-in-part?
  "Whether the run published while it left records out, and said so."
  [run]
  (= [true :partial 3 :partial] (ending run)))

(defn- ^{:stratum 1} unjudged?
  "Whether the run's file has every record, each failed with no verdict
   and no delivery, by id and in its totals."
  [run]
  (and (= fx/ids (mapv :record/id (outcomes run)))
       (every? (comp #{[:failed :unchecked {}]} (juxt :record/processing :record/verdict :record/deliveries))
               (outcomes run))
       (= [{:failed (count fx/ids)} {:unchecked (count fx/ids)} {}]
          ((juxt :records/by-processing :records/by-verdict :records/by-delivery) (counts run)))))

(defn- ^{:stratum 1} delivery-totals
  "The run's delivery totals for the publish stage, as its file has them."
  [run]
  (get-in (counts run) [:records/by-delivery (:publish fx/stage-names)]))

(defn- ^{:stratum 1} separate-states?
  "Whether the outcome says that the record was processed, as no stage of
   these runs fails to, what the rules said of it and, unless they rejected
   it, how its delivery ended."
  [{:record/keys [processing verdict] :as outcome}]
  (and (= :processed processing)
       (contains? #{:accepted :rejected} verdict)
       (= (= :accepted verdict) (some? (delivery outcome)))))

(defn- ^{:stratum 1} ids-by
  "The record ids the run's file has under each value of `f`, sorted."
  [f run]
  (update-vals (group-by f (outcomes run)) (comp (partial into (sorted-set)) (partial map :record/id))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} policy
  "Under :require-complete a run that leaves a record out fails, and one
   with a rejection sends nothing. Under :allow-partial it ends :partial,
   with an exit status of its own and the rejections in its file."
  [observed]
  (let [{:keys [partial complete-with-rejections complete-with-failures]} observed
        rejections (filter (comp #{:rejected} :record/verdict) (outcomes partial))]
    (result :outcomes/policy :reason/policy (cons (first fx/deliveries) fx/complete-policy) observed
            [(undelivered? complete-with-rejections)
             (= [] (:requests complete-with-rejections))
             (= :publication (:error-kind (stage-run complete-with-rejections :publish)))
             (undelivered? complete-with-failures)
             (= :delivery (:error-kind (stage-run complete-with-failures :publish)))
             (published-in-part? partial)
             (= [(count fx/rejected) #{[:required-value]}]
                [(count rejections) (set (map :rule/ids rejections))])])))

(defn ^{:stratum 2} verdict-or-error
  "A rule that rejected records ran. A validator that gave no verdict
   rejected none, and nothing was published. Its run's file says each record
   failed, with no verdict and no delivery; one refused before it read any
   has no file."
  [observed]
  (let [judged (get observed :partial)
        broken (for [{:fixture/keys [id expect]} fx/broken-validators
                     :let [run (get observed id)]]
                 [(false? (:success? run))
                  (= [] (:requests run))
                  (if (= :quality-rule/unresolved expect)
                    (= [[expect] [] nil] ((juxt :problems :stage-runs :file) run))
                    (and (unjudged? run)
                         (= [:execution #{expect}]
                            ((juxt :error-kind (comp set :rule-errors)) (stage-run run :check)))))])]
    (result :outcomes/verdict-or-error :reason/verdict-or-error
            (cons (first fx/deliveries) fx/broken-validators) observed
            (into [(= :completed (:status (stage-run judged :check)))
                   (= [] (:rule-errors (stage-run judged :check)))
                   (= (count fx/rejected) (:violations (stage-run judged :check)))]
                  cat
                  broken))))

(defn ^{:stratum 2} every-record
  "The file of each run whose rules gave a verdict has one outcome for each
   of the 100 records, whatever the policy and the sink made of them, and
   its totals say each was processed."
  [observed]
  (let [fixtures (into fx/deliveries (concat fx/complete-policy fx/broken-receipts))]
    (result :outcomes/every-record :reason/every-record fixtures observed
            (mapcat (fn [run]
                      [(= fx/ids (mapv :record/id (outcomes run)))
                       (= (count fx/ids) (:records/total (counts run)))
                       (= {:processed (count fx/ids)} (:records/by-processing (counts run)))
                       (every? separate-states? (outcomes run))])
                    (map (comp observed :fixture/id) fixtures)))))

(defn ^{:stratum 2} by-state
  "The file of the run that left records out has the fixture's 7 rejected,
   90 delivered, 2 failed and 1 unknown, by id and in its totals."
  [observed]
  (let [run (get observed :partial)]
    (result :outcomes/by-state :reason/by-state [(first fx/deliveries)] observed
            [(= {:accepted fx/accepted :rejected fx/rejected} (ids-by :record/verdict run))
             (= {:delivered fx/delivered :failed fx/failed :unknown fx/unknown nil fx/rejected}
                (ids-by delivery run))
             (= {:accepted 93 :rejected 7} (:records/by-verdict (counts run)))
             (= {:delivered 90 :failed 2 :unknown 1} (delivery-totals run))])))

(defn ^{:stratum 2} receipts
  "Receipts that do not account for each record once fail the run, name the
   record, and confirm no delivery. Ones that do name each open record."
  [observed]
  (let [sound (get observed :partial)]
    (result :outcomes/receipts :reason/receipts (cons (first fx/deliveries) fx/broken-receipts) observed
            (into [(= [fx/failed fx/unknown] ((juxt :failed :unknown) (ids-by delivery sound)))]
                  (mapcat (fn [{:fixture/keys [id expect]}]
                            (let [run      (get observed id)
                                  problems (:receipt/problems (stage-run run :publish))]
                              [(undelivered? run)
                               (contains? (set (map (juxt :receipt/problem :receipt/record-id) problems)) expect)
                               (= fx/accepted (:unknown (ids-by delivery run)))])))
                  fx/broken-receipts))))

(defn ^{:stratum 2} recovery
  "A recovery sends only the failed records, and the unknown one only when
   the stage allows it. The service takes no confirmed record twice. The
   delivery totals follow, and the others stay those of the first run. Both
   recoveries end :partial, for the rejected records are still left out."
  [observed]
  (let [{first-run :partial :keys [recovery repeatable-recovery]} observed
        processed (juxt :records/total :records/by-processing :records/by-verdict)]
    (result :outcomes/recovery :reason/recovery fx/deliveries observed
            [(published-in-part? recovery)
             (published-in-part? repeatable-recovery)
             (= [(vec fx/failed)] (:requests recovery))
             (= [(vec fx/unknown)] (:requests repeatable-recovery))
             (= {:delivered (into fx/delivered fx/failed) :unknown fx/unknown nil fx/rejected}
                (ids-by delivery recovery))
             (= {:delivered fx/accepted nil fx/rejected} (ids-by delivery repeatable-recovery))
             (= [{:delivered 92 :unknown 1} {:delivered 93}]
                (map delivery-totals [recovery repeatable-recovery]))
             (= (merge (zipmap fx/accepted (repeat 1)) (zipmap fx/unknown (repeat 2)))
                (:taken repeatable-recovery))
             (= (zipmap fx/accepted (repeat 1)) (:taken recovery))
             (apply = (map (comp processed counts) [first-run recovery repeatable-recovery]))
             (= [(:run-id first-run) (:run-id recovery)]
                (map (comp :pipeline-run/recovers :file) [recovery repeatable-recovery]))])))

(comment
  (every-record {}))
