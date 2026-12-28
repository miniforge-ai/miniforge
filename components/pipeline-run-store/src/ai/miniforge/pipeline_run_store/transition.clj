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
(ns ai.miniforge.pipeline-run-store.transition
  "The changes a run's state goes through: it begins, a stage's attempt
   starts and ends, a new owner takes over, and it ends. Each function is
   pure and returns the next state, or a `:conflict` anomaly when the state
   does not allow the change."
  (:require
   [ai.miniforge.pipeline-run-store.refusal :as refusal]
   [ai.miniforge.pipeline-run-store.schema :as schema]
   [ai.miniforge.pipeline-run-store.stage-schema :as stage]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refusal
  "A `:conflict` anomaly that names its reason."
  [message-key params]
  (refusal/refusal :conflict message-key params))

(defn- ^{:stratum 0} pending-stage [{:stage/keys [name dependencies]}]
  {:stage/name         name
   :stage/dependencies (vec dependencies)
   :stage/status       :pending
   :stage/attempts     []})

(defn- ^{:stratum 0} ready?
  "True when stage `stage-id` waits for nothing but its own start."
  [{:run/keys [stages]} stage-id]
  (let [{:stage/keys [status dependencies]} (get stages stage-id)]
    (and (= :pending status)
         (every? #(= :completed (get-in stages [% :stage/status])) dependencies))))

(defn- ^{:stratum 0} stop-if-incomplete
  "`state` with every pending stage skipped once some stage has ended without
   completing: such a run finishes what is running and starts nothing more."
  [{:run/keys [stages] :as state}]
  (let [incomplete? (some (comp #{:failed :cancelled :unknown} :stage/status) (vals stages))
        skipped     #(cond-> %
                       (= :pending (:stage/status %)) (-> (assoc :stage/status :skipped) (dissoc :stage/retry-at)))]
    (cond-> state
      incomplete? (update :run/stages update-vals skipped))))

(defn- ^{:stratum 0} close-attempt
  "`state` with stage `stage-id`'s last attempt ended with `outcome`, and
   the stage given `status`. `result-hash` is nil when it has no result, and
   `retry-at` when the stage does not wait to be tried again."
  [state stage-id {:keys [outcome result-hash status at retry-at]}]
  (let [closed (fn [{:stage/keys [attempts] :as stage}]
                 (let [attempt (cond-> (assoc (peek attempts) :attempt/outcome outcome :attempt/ended-at at)
                                 result-hash (assoc :attempt/result-hash result-hash))]
                   (cond-> (assoc stage
                                  :stage/status status
                                  :stage/attempts (conj (pop attempts) attempt))
                     retry-at (assoc :stage/retry-at retry-at))))]
    (update-in state [:run/stages stage-id] closed)))

(defn- ^{:stratum 0} known-child
  "The id of a stage in `children` that `state` already has, or nil."
  [state children]
  (some #(when (contains? (:run/stages state) %) %) (map :stage/id children)))

(defn ^{:stratum 0} running-attempt
  "What names stage `stage-id`'s running attempt when its end is recorded,
   or nil when no attempt at it is running. It names the execution too: one
   that replaced another numbers its attempts and its owners from 1 again."
  [{:run/keys [execution-id] :as state} stage-id]
  (let [{:stage/keys [status attempts]} (get-in state [:run/stages stage-id])]
    (when (= :running status)
      (assoc (select-keys (peek attempts) [:attempt/number :attempt/epoch])
             :run/execution-id execution-id
             :stage/id stage-id))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} begin
  "The state of a new run of admitted `plan`, owned by process `pid`."
  [{:keys [plan execution-id implementation pid at]}]
  {:run/state-version  schema/state-version
   :run/execution-id   execution-id
   :run/plan           plan
   :run/implementation implementation
   :run/status         :running
   :run/owner          {:owner/epoch 1 :owner/pid pid :owner/claimed-at at}
   :run/created-at     at
   :run/stages         (into {} (map (juxt :stage/id pending-stage)) (:plan/stages plan))
   :run/ended-stages   []})

(defn- ^{:stratum 1} with-children
  "`state` with `children`, the definitions of the stages that stage
   `parent-id` spawned. Every stage that depended on the parent waits for
   them too."
  [state parent-id children]
  (let [ids       (map :stage/id children)
        dependent (fn [{:stage/keys [dependencies] :as stage}]
                    (cond-> stage
                      (some #{parent-id} dependencies) (update :stage/dependencies into ids)))
        added     (fn [child]
                    (assoc (pending-stage child)
                           :stage/spawned-by parent-id
                           :stage/definition child))]
    (-> state
        (update :run/stages update-vals dependent)
        (update :run/stages into (map (juxt :stage/id added)) children))))

(defn- ^{:stratum 1} interrupted
  "`state` after the owner of stage `stage-id`'s running attempt died. The
   stage waits to run again when the attempt is repeatable. Otherwise it
   ends `:unknown`."
  [at state stage-id]
  (if (:attempt/repeatable? (peek (get-in state [:run/stages stage-id :stage/attempts])))
    (close-attempt state stage-id {:outcome :interrupted :status :pending :at at})
    (-> state
        (close-attempt stage-id {:outcome :interrupted :status :unknown :at at})
        (update :run/ended-stages conj stage-id))))

(defn- ^{:stratum 1} ended-refusal
  "Why nothing more can be recorded in the run, or nil while it runs."
  [{:run/keys [status execution-id]}]
  (when (not= :running status)
    (refusal :state/run-ended {:run execution-id :status status})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} take-over
  "`state` owned by process `pid`, with the next epoch, after its earlier
   owner died. No attempt is running in it any more; see `interrupted`.
   When some stage did not complete, the pending ones are skipped, those that
   wait to run again included."
  [state {:keys [pid at]}]
  (or (ended-refusal state)
      (let [epoch   (inc (get-in state [:run/owner :owner/epoch]))
            owned   (assoc state :run/owner {:owner/epoch epoch :owner/pid pid :owner/claimed-at at})
            running (filter (partial running-attempt state) (keys (:run/stages state)))]
        (stop-if-incomplete (reduce (partial interrupted at) owned running)))))

(defn ^{:stratum 2} start-attempt
  "`state` with the next attempt at stage `stage-id` running. `repeatable?`
   says whether the stage may run again when nobody knows how this attempt
   ended. Refused when the stage is not ready. Its `:stage/retry-at` is for
   the owner to wait for and refuses nothing: a cancelled run ends a stage
   that waits by one more attempt, and a clock may be set back."
  [state stage-id {:keys [repeatable? at]}]
  (let [stage (get-in state [:run/stages stage-id])
        next-attempt {:attempt/number      (inc (count (:stage/attempts stage)))
                      :attempt/epoch       (get-in state [:run/owner :owner/epoch])
                      :attempt/repeatable? repeatable?
                      :attempt/started-at  at}]
    (or (ended-refusal state)
        (cond
          (nil? stage)
          (refusal :state/stage-unknown {:run (:run/execution-id state) :stage stage-id})

          (not (ready? state stage-id))
          (refusal :state/stage-not-ready {:stage stage-id :status (:stage/status stage)})

          :else
          (-> state
              (assoc-in [:run/stages stage-id :stage/status] :running)
              (update-in [:run/stages stage-id] dissoc :stage/retry-at)
              (update-in [:run/stages stage-id :stage/attempts] conj next-attempt))))))

(defn ^{:stratum 2} end-attempt
  "`state` after `attempt`, as `running-attempt` named it, ended with
   `:outcome`. `:children` are the definitions of the stages it spawned, and
   `:result-hash` is the hash of the file that holds its result, if it has
   one. With `:retry-at`, which only a transient failure may have, the stage
   has not ended: it waits to be started again. Once some stage did not
   complete, the pending ones are skipped, new children included. Refused
   when `attempt` is not the one running, because its owner was replaced or
   its stage has ended, and when it is nil."
  [state {stage-id :stage/id :as attempt} {:keys [outcome children retry-at] :as end}]
  (let [status (get stage/attempt-outcome->stage-status outcome)
        child  (known-child state children)]
    (or (ended-refusal state)
        (cond
          (or (nil? attempt) (not= attempt (running-attempt state stage-id)))
          (refusal :state/attempt-stale {:stage stage-id :attempt (:attempt/number attempt)})

          child
          (refusal :state/child-exists {:stage stage-id :child child})

          (and retry-at (not= :transient-failure outcome))
          (refusal :state/not-retryable {:stage stage-id :outcome outcome})

          retry-at
          (stop-if-incomplete (close-attempt state stage-id (assoc end :status :pending)))

          :else
          (let [ended (-> state
                          (close-attempt stage-id (assoc end :status status))
                          (update :run/ended-stages conj stage-id))]
            (stop-if-incomplete (cond-> ended
                                  (= :completed status) (with-children stage-id children))))))))

(defn ^{:stratum 2} end-run
  "`state` ended with `status`. Refused while a stage is pending or running,
   and as :completed or :partial unless every stage completed."
  [state {:keys [status at]}]
  (let [prevents?        (if (#{:completed :partial} status)
                           (complement #{:completed})
                           #{:pending :running})
        [stage-id stage] (first (filter (comp prevents? :stage/status val) (:run/stages state)))]
    (or (ended-refusal state)
        (if stage
          (refusal :state/run-unfinished {:run    (:run/execution-id state)
                                          :end    status
                                          :stage  stage-id
                                          :status (:stage/status stage)})
          (assoc state :run/status status :run/ended-at at)))))

(comment
  (running-attempt {:run/stages {}} (random-uuid)))
