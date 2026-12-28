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
(ns ai.miniforge.job-runner.fake-runner
  "A one-worker runner for testing conformance. Options in `breaks`
   simulate adapter defects. `:lifo` selects a valid scheduling order."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner.conformance-scenario :as sc]
   [ai.miniforge.job-runner.interface.protocol :as protocol]
   [ai.miniforge.job-runner.refusal :as refusal]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} shape
  "How many runs the fake runs at once, and how many launches it holds
   running or queued, as a conformance harness states them."
  {:concurrency 1 :capacity 2})

(def ^{:stratum 0} lifo-capacity
  "The capacity of the LIFO fake: one running and two queued, so the order
   it takes queued launches in differs from FIFO."
  3)

(def ^{:stratum 0} shutdown-wait-ms
  "How long `shutdown!` waits for the running launch: the second a
   conformance harness allows."
  1000)

(defn ^{:stratum 0} holds?
  "Whether a claim's answer lets the run go ahead, unless `breaks` says to
   ignore it, or to ignore only an answer of nil or false."
  [breaks answer]
  (or (breaks :ignores-claims)
      (and (or answer (breaks :runs-on-nil)) (not (anomaly/anomaly? answer)))))

(defn ^{:stratum 0} ending
  "How the conformance `script`'s workflow for the launch ends. A workflow
   that loads calls `observe!` first."
  [{:keys [workflows observe!]} {:launch/keys [run-id workflow inputs]}]
  (let [ends-as (get workflows (:id workflow))]
    (when-not (= :unknown ends-as) (observe! run-id inputs))
    (cond (map? ends-as) (do @(:blocks ends-as) :completed)
          (#{:throws :unknown} ends-as) :failed
          :else ({:completes :completed :fails :failed :cancels :cancelled} ends-as))))

(defn ^{:stratum 0} admitted
  "`state` with `launch` running or queued, or with why it is refused."
  [breaks {:keys [running queued room shut?] :as state} {:launch/keys [run-id] :as launch}]
  (let [running-duplicate? (= run-id (:launch/run-id running))
        duplicate? (or running-duplicate? (some #(= run-id (:launch/run-id %)) queued))
        repeats? (or (breaks :starts-twice) (and (not running-duplicate?) (breaks :starts-queued-twice)))]
    (cond (and shut? (not (breaks :accepts-after-shutdown))) (assoc state :refused :anomalies.job-runner/shut-down)
          (and duplicate? (or (not repeats?) (>= (count queued) room)))
          (assoc state :refused :anomalies.job-runner/already-started)
          (nil? running) (assoc state :running launch :refused nil)
          (or (< (count queued) room) (breaks :unbounded)) (assoc state :queued (conj queued launch) :refused nil)
          :else (assoc state :refused :anomalies.job-runner/queue-full))))

(defn ^{:stratum 0} advanced
  "`state` once its running launch ends: a queued one, if any, runs next,
   the oldest, or the newest when `breaks` has `:lifo`."
  [breaks {:keys [queued] :as state}]
  (if (breaks :lifo)
    (assoc state :running (peek queued) :queued (cond-> queued (seq queued) pop))
    (assoc state :running (first queued) :queued (vec (rest queued)))))

(defn- ^{:stratum 0} admission-breaks
  [breaks run-id arrived ready]
  (if (and (breaks :races-duplicate) (= run-id (sc/id sc/simultaneous-run)))
    (do
      (when (= 2 (swap! arrived inc)) (deliver ready true))
      @ready
      (conj breaks :starts-twice))
    breaks))

(defn- ^{:stratum 0} refusal-after-admission?
  [breaks {:launch/keys [run-id workflow]}]
  (or (and (breaks :refuses-unheld-after-admission)
           (#{(sc/id 3) (sc/id 4)} run-id)
           (= "completes" (:id workflow)))
      (and (breaks :refuses-blocked-after-admission) (= (sc/id 2) run-id) (= "blocks" (:id workflow)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} work!
  "Run `launch`, then each launch queued behind it, on this thread."
  [state script breaks launch]
  (loop [{:launch/keys [claim! finish!] :as l} launch]
    (when-not (and (breaks :drops-accepted) (= (sc/id 2) (:launch/run-id l))
                   (= "blocks" (get-in l [:launch/workflow :id])))
      (let [premature (when (and (breaks :runs-before-claim) (= "throws" (get-in l [:launch/workflow :id])))
                        (ending script l))]
        (when (holds? breaks (try+ (claim!) (catch Object _ (refusal/on-throw &throw-context (constantly nil)))))
          (finish! (or premature (ending script l)))
          (when (breaks :finishes-twice) (finish! :completed)))))
    (when-let [queued (:running (swap! state (partial advanced breaks)))]
      (recur queued))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} runner
  "A runner for the conformance `script` that holds `capacity` launches,
   with the guarantees `breaks` names broken. `shutdown!` waits up to a
   second."
  [script breaks capacity]
  (let [state (atom {:queued [] :room (dec capacity)})
        arrived (atom 0)
        ready (promise)
        refused-duplicate (atom nil)]
    (reify protocol/JobRunner
      (start! [this {:launch/keys [run-id inputs] :as launch}]
        (let [admission (admission-breaks breaks run-id arrived ready)
              [before after] (swap-vals! state #(admitted admission % launch))
              refused (:refused after)
              work #(work! state script breaks launch)]
          (cond
            (and (breaks :blocks-when-full) (= :anomalies.job-runner/queue-full refused))
            (do (sc/within state #(< (count (:queued @state)) (:room @state)) Long/MAX_VALUE)
                (protocol/start! this launch))
            refused (do (when (and (breaks :repeats-at-shutdown) (= run-id (sc/id sc/simultaneous-run))
                                   (= :anomalies.job-runner/already-started refused))
                          (reset! refused-duplicate launch))
                        (when (breaks ({:anomalies.job-runner/queue-full :runs-overflow
                                        :anomalies.job-runner/shut-down :runs-after-shutdown} refused))
                          ((:observe! script) run-id inputs))
                        (refusal/refusal :unavailable refused {}))
            :else (do (when-not (:running before) (if (breaks :runs-in-start) (work) (future (work))))
                      (if (refusal-after-admission? breaks launch)
                        (refusal/refusal :unavailable :anomalies.job-runner/already-started {})
                        {:job-runner/run-id run-id})))))
      (shutdown! [_]
        (let [keep? (breaks :keeps-queued)
              [before _] (swap-vals! state #(cond-> (assoc % :shut? true) (not keep?) (assoc :queued [])))]
          (when (breaks :runs-dropped)
            (doseq [{:launch/keys [run-id inputs]} (:queued before)]
              ((:observe! script) run-id inputs)))
          (sc/within state #(nil? (:running @state))
                     (if (breaks :waits-for-shutdown) Long/MAX_VALUE shutdown-wait-ms))
          (when-let [{:launch/keys [claim! finish!] :as duplicate} @refused-duplicate]
            (claim!)
            (finish! (ending script duplicate)))
          {:job-runner/dropped (if keep? #{} (set (map :launch/run-id (:queued before))))
           :job-runner/unfinished (set (keep :launch/run-id [(:running @state)]))})))))

(comment
  (admitted #{} {:queued [] :room 1} {:launch/run-id (random-uuid)}))
