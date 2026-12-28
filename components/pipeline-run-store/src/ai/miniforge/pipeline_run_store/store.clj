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
(ns ai.miniforge.pipeline-run-store.store
  "Runs kept in a directory, each with one owner at a time. A run is stored
   under its plan's run id, so the store has one run per request key: a new
   one replaces the last, once that has ended.

   A process owns a run from its claim to its release, and every write
   names the revision it read. So an owner that lost the run, however that
   came about, cannot change it."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [ai.miniforge.pipeline-run-store.owner-lock :as owner-lock]
   [ai.miniforge.pipeline-run-store.record :as record]
   [ai.miniforge.pipeline-run-store.refusal :refer [refusal]]
   [ai.miniforge.pipeline-run-store.result :as result]
   [ai.miniforge.pipeline-run-store.transition :as transition]
   [clojure.java.io :as io])
  (:import
   [java.lang ProcessHandle]
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} open
  "The store in directory `dir`. Nothing is created before the first claim."
  [dir]
  {:store/owners  (io/file dir "owners")
   :store/results (io/file dir "results")
   :store/runs    (ledger-store/file-ledger (io/file dir "runs"))})

(defn- ^{:stratum 0} claimant
  "This process, as a new owner of a run."
  []
  {:pid (.pid (ProcessHandle/current)) :at (Instant/now)})

(defn- ^{:stratum 0} uninterrupted
  "`(f)` with the thread's interrupt flag clear, and set again afterwards.
   File locks and channels fail on a pending interrupt, and a run that is
   being cancelled must still record how its stage ended."
  [f]
  (let [interrupted? (Thread/interrupted)]
    (try
      (f)
      (finally
        (when interrupted?
          (.interrupt (Thread/currentThread)))))))

(defn- ^{:stratum 0} changed-pin
  "The message key and params for why the run in `state` cannot go on as
   `plan` run by `implementation`, or nil when it can."
  [{:run/keys [execution-id] :as state} {:keys [plan implementation]}]
  (cond
    (not= plan (:run/plan state))
    [:store/plan-changed {:run execution-id}]

    (not= implementation (:run/implementation state))
    [:store/implementation-changed {:run     execution-id
                                    :started (:run/implementation state)
                                    :current implementation}]))

(defn- ^{:stratum 0} worth-resuming?
  "Whether the run in `state` has not ended and some stage of it ever
   started. Without one there is nothing that a new run would repeat."
  [{:run/keys [status stages]}]
  (and (= :running status)
       (boolean (some (comp seq :stage/attempts) (vals stages)))))

(defn- ^{:stratum 0} claimed
  "The run of `plan` as this process owns it, once `(next-state state)` is
   stored; or the anomaly that stopped it, with the claim given up. A value
   that is not an admitted plan is refused before anything is looked up in
   it, so before its run id names a file: `plan/encode` takes only one that
   admission builds."
  [{:store/keys [owners results runs]} plan next-state]
  (anomaly/let-ok [_      (when (anomaly/anomaly? (plan/encode plan))
                            (refusal :invalid-input :store/not-a-plan {}))
                   run-id (:plan/run-id plan)
                   lock   (owner-lock/claim! owners run-id)]
    (let [current (try
                    (anomaly/let-ok [found (record/stored runs run-id)
                                     state (next-state (:state found))]
                      (record/write! runs run-id (:revision found) state))
                    (catch Throwable e
                      (owner-lock/release! lock)
                      (throw e)))]
      (if (anomaly/anomaly? current)
        (do (owner-lock/release! lock)
            current)
        {:owned/results results
         :owned/runs    runs
         :owned/run-id  run-id
         :owned/lock    lock
         :owned/current (atom current)}))))

(defn ^{:stratum 0} current-state
  "The owned run's state as it was last written."
  [{:owned/keys [current]}]
  (:state @current))

(defn ^{:stratum 0} release!
  "Stop owning the run. One that has not ended can then be resumed."
  [{:owned/keys [lock]}]
  (owner-lock/release! lock))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-state
  "The state of run `run-id`, nil when the store has none, or an anomaly
   when it cannot be read. Its owner may be changing it."
  [{:store/keys [runs]} run-id]
  (uninterrupted #(anomaly/let-ok [found (record/stored runs run-id)]
                    (:state found))))

(defn ^{:stratum 1} start!
  "Begin a run of `plan` and own it. Refused while the store has an
   unfinished run of the same id that started some stage, unless `replace?`
   says to give that up.
   The results of the run it replaces are deleted, once its own state is on
   disk."
  [store {:keys [plan implementation replace?]}]
  (let [started (fn [{:run/keys [execution-id] :as state}]
                  (if (and (worth-resuming? state) (not replace?))
                    (refusal :conflict :store/run-unfinished
                             {:run (:plan/run-id plan) :execution execution-id})
                    (transition/begin (assoc (claimant)
                                             :plan           plan
                                             :execution-id   (random-uuid)
                                             :implementation implementation))))]
    (uninterrupted #(anomaly/let-ok [owned (claimed store plan started)]
                      (result/delete-replaced! (:store/results store) (current-state owned))
                      owned))))

(defn ^{:stratum 1} resume!
  "Own the unfinished run of `plan` whose owner died, to go on with it.
   Refused when there is none, when it has ended, and when it was started
   from another plan or by another implementation."
  [store {:keys [plan] :as wanted}]
  (let [resumed (fn [state]
                  (let [[reason params] (when state (changed-pin state wanted))]
                    (cond
                      (nil? state) (refusal :not-found :store/run-unknown {:run (:plan/run-id plan)})
                      reason       (refusal :conflict reason params)
                      :else        (transition/take-over state (claimant)))))]
    (uninterrupted #(claimed store plan resumed))))

(defn ^{:stratum 1} update!
  "Change the owned run's state to `(f state)`, and return it once it is on
   disk. When `f` or the write refuses, return that anomaly instead; the
   state is then as it was. Refused once this process released the run, which
   it cannot do while a change is under way."
  [{:owned/keys [runs run-id lock current]} f]
  (let [change (fn []
                 (let [{:keys [state revision]} @current]
                   (anomaly/let-ok [next-state (f state)
                                    written    (record/write! runs run-id revision next-state)]
                     (reset! current written)
                     next-state)))]
    (uninterrupted #(owner-lock/while-held
                     lock change (fn [] (refusal :conflict :store/run-released {:run run-id}))))))

(defn ^{:stratum 1} ended-results
  "[[stage-id result] ...] for every stage of the owned run that ended, in
   that order. The first anomaly stops the read."
  [{:owned/keys [results] :as owned}]
  (let [state (current-state owned)
        read  (fn [ended stage-id]
                (let [stored (result/stored results state stage-id)]
                  (if (anomaly/anomaly? stored)
                    (reduced stored)
                    (conj ended [stage-id stored]))))]
    (uninterrupted #(reduce read [] (:run/ended-stages state)))))

(defn ^{:stratum 1} stage-result
  "What stage `stage-id` of the run in `state` produced; see
   `result/stored`."
  [{:store/keys [results]} state stage-id]
  (uninterrupted #(result/stored results state stage-id)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} end-attempt!
  "Store the `:result` of `attempt`, and only then record that it ended.
   Nothing is stored for an attempt that is no longer the one running."
  [{:owned/keys [results] :as owned} attempt {:keys [result] :as end}]
  (update! owned
           (fn [state]
             (anomaly/let-ok [_           (transition/end-attempt state attempt end)
                              result-hash (result/write! results state attempt result)]
               (transition/end-attempt state attempt (assoc end :result-hash result-hash))))))

(comment
  (run-state (open "/tmp/runs") (random-uuid)))
