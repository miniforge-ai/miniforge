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
(ns ai.miniforge.etl.qualification.record-outcomes-fixtures
  "Fixtures for the record outcomes gate, as plain data so the report can
   hash them: 100 records, what the sink answers for them, and the faults.

   Every pipeline is Ingest → Check → Publish. Each fixture is one run:
   :fixture/publication is the policy it declares, :fixture/answers what the
   sink says of a record other than that it has it, :fixture/receipts how
   the sink breaks its receipts, :fixture/rule the custom rule the Check
   stage names, and :fixture/recovers the earlier fixture it goes on from.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} stage-names
  "The names of the three stages of every pipeline of the gate."
  {:ingest "Ingest" :check "Check" :publish "Publish"})

(def ^{:stratum 0} record-count
  "How many records every run of the gate reads."
  100)

(def ^{:stratum 0} ^:private id-format
  "A record's id from its number, so that the ids sort in reading order."
  "r-%03d")

(def ^{:stratum 0} rejected
  "The ids of the records without a :value, which the Check stage's rule
   requires."
  (sorted-set "r-010" "r-020" "r-030" "r-040" "r-050" "r-060" "r-070"))

(def ^{:stratum 0} failed
  "The ids the sink does not take."
  (sorted-set "r-081" "r-082"))

(def ^{:stratum 0} unknown
  "The id the sink takes without confirming it, as when its answer is lost."
  (sorted-set "r-083"))

(def ^{:stratum 0} broken-validators
  "Validators that give no verdict. :fixture/expect is the error each one
   has to end in. The policy would let a rejection by."
  [{:fixture/id          :validator-timeout
    :fixture/publication :allow-partial
    :fixture/rule        :times-out
    :fixture/expect      :rule/threw}
   {:fixture/id          :validator-parse-error
    :fixture/publication :allow-partial
    :fixture/rule        :parse-error
    :fixture/expect      :rule/threw}
   {:fixture/id          :validator-unavailable
    :fixture/publication :allow-partial
    :fixture/rule        :no-such-rule
    :fixture/expect      :quality-rule/unresolved}])

(defn- ^{:stratum 0} broken-receipt
  "A sink that breaks the first record's receipt as `fault` says, and has to
   be refused for `problem`."
  [fault problem]
  {:fixture/id          fault
   :fixture/publication :allow-partial
   :fixture/receipts    fault
   :fixture/expect      problem})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ids
  "The ids of the records, in order."
  (mapv (partial format id-format) (range 1 (inc record-count))))

(def ^{:stratum 1} ^:private answers
  "What the sink says of each record it does not acknowledge."
  (merge (zipmap failed (repeat :failed)) (zipmap unknown (repeat :unknown))))

(def ^{:stratum 1} broken-receipts
  "Sinks whose receipts do not account for each record once. :fixture/expect
   is the problem each one has to be refused for. It names the first record."
  [(broken-receipt :malformed :receipt/malformed)
   (broken-receipt :contradictory :receipt/contradictory)
   (broken-receipt :duplicate :receipt/duplicate)
   (broken-receipt :missing :receipt/missing)])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} accepted
  "The ids of the records the Check stage's rule accepts."
  (into (sorted-set) (remove rejected) ids))

(def ^{:stratum 2} delivered
  "The ids of the records the sink takes and confirms."
  (into (sorted-set) (remove (into (into rejected failed) unknown)) ids))

(def ^{:stratum 2} records
  "The records every run reads. Each has a :value but the rejected ones."
  (mapv (fn [id] (cond-> {:id id} (not (rejected id)) (assoc :value 1))) ids))

(def ^{:stratum 2} deliveries
  "One run that leaves records out, the recovery of it, and the recovery of
   that by a stage that says a repeat does no harm."
  [{:fixture/id          :partial
    :fixture/publication :allow-partial
    :fixture/answers     answers}
   {:fixture/id          :recovery
    :fixture/publication :allow-partial
    :fixture/recovers    :partial}
   {:fixture/id          :repeatable-recovery
    :fixture/publication :allow-partial
    :fixture/repeatable? true
    :fixture/recovers    :recovery}])

(def ^{:stratum 2} complete-policy
  "Runs under :require-complete: one whose rule rejects records, and one
   whose rule accepts them all while the sink does not take them all."
  [{:fixture/id          :complete-with-rejections
    :fixture/publication :require-complete}
   {:fixture/id          :complete-with-failures
    :fixture/publication :require-complete
    :fixture/rule        :accepts
    :fixture/answers     answers}])

(comment
  (frequencies (map (comp some? :value) records)))
