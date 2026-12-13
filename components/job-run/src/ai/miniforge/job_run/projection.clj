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
(ns ai.miniforge.job-run.projection
  "Projects a run onto job-contract's `Job` record, and an event onto its
   `Event` record. Times come from when each machine instance first
   entered a state.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} cancel-outcomes
  "The cancellation outcome each state of its cancel control reports."
  {:applied :applied :verified :applied :refused :failed})

(def ^{:stratum 0} cleanup-outcomes
  "The cleanup outcome each environment state reports once cleanup began."
  {:released :applied :uncertain :uncertain})

(defn- ^{:stratum 0} entered-at
  [instance state]
  (get-in instance [:entered-at state]))

(defn- ^{:stratum 0} timeline
  [requested-at applied-at verified-at outcome]
  (into {} (filter val) {:requested-at requested-at :applied-at applied-at
                         :verified-at verified-at :outcome outcome}))

(defn- ^{:stratum 0} by-queue-time
  "Controls in the order they were queued, ties broken by control id."
  [controls]
  (sort-by (juxt (comp :queued :entered-at val) key) controls))

(defn ^{:stratum 0} event
  "`event` as an `Event` record, omitting private reconciliation data."
  [event]
  (update-keys (dissoc event :event/control-intent :event/cancel-before-start? :event/provider-control? :event/control-proof
                       :event/acceptance-protocol :event/acceptance-proof)
               (comp keyword name)))

(defn- ^{:stratum 0} dimension-state
  [run dimension]
  {:state (get-in run [:run/dimensions dimension :state])})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} domain
  [{:run/keys [candidate-hash] :as run}]
  (cond-> (dimension-state run :domain)
    candidate-hash (assoc :candidate-hash candidate-hash)))

(defn- ^{:stratum 1} control-status
  [[control-id {:keys [kind state] :as control}]]
  (merge {:control-id control-id :kind kind :state state}
         (timeline (entered-at control :queued) (entered-at control :applied) (entered-at control :verified) nil)))

(defn- ^{:stratum 1} cancellation
  "The timeline of the first cancel control, in queue order, that took
   effect; else of the first still queued; else of the last refused."
  [run]
  (let [cancels (->> (by-queue-time (:run/controls run))
                     (map val)
                     (filter (comp #{:cancel} :kind)))
        cancel (or (first (filter (comp #{:applied :verified} :state) cancels))
                   (first (filter (comp #{:queued} :state) cancels))
                   (last cancels))]
    (if cancel
      (timeline (entered-at cancel :queued) (entered-at cancel :applied)
                (entered-at cancel :verified) (get cancel-outcomes (:state cancel)))
      {})))

(defn- ^{:stratum 1} cleanup
  "Cleanup begins when the environment starts releasing. An environment
   left uncertain reports so whether or not a release began."
  [run]
  (let [environment (get-in run [:run/dimensions :environment])
        requested-at (entered-at environment :releasing)
        released-at (when requested-at (entered-at environment :released))
        state (:state environment)
        outcome (when (or requested-at (= :uncertain state)) (get cleanup-outcomes state))]
    (timeline requested-at released-at released-at outcome)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} job
  "`run` as a `Job` record, its controls in the order they were queued."
  [{:run/keys [id workflow created-at revision history-hash policy-revision attempt controls] :as run}]
  (let [execution (assoc (dimension-state run :execution) :attempt attempt)
        statuses (mapv control-status (by-queue-time controls))]
    {:run-id            id
     :workflow          workflow
     :created-at        created-at
     :revision          revision
     :history-hash      history-hash
     :policy-revision   policy-revision
     :execution         execution
     :environment       (dimension-state run :environment)
     :domain            (domain run)
     :delivery          (dimension-state run :delivery)
     :cancellation      (cancellation run)
     :cleanup           (cleanup run)
     :pending-approvals []
     :controls          statuses}))

(comment
  (event {:event/dimension :execution :event/to :running :event/at (java.time.Instant/now)})
  (timeline nil nil nil :uncertain))
