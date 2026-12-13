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
(ns ai.miniforge.job-runner.conformance
  "Checks the shared JobRunner contract through its port. Each group uses
   a fresh adapter, bounds its start and shutdown calls, and releases its workflow
   gate on exit. See `interface/check-adapter`."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner.conformance-scenario :as sc]
   [ai.miniforge.job-runner.port :as port]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fresh
  [harness]
  (let [observed (atom []) trace (atom {}) gate (promise)
        observe! (fn [run-id inputs]
                   (swap! trace update run-id (fnil conj []) :work)
                   (swap! observed conj [run-id inputs]))]
    {:runner ((:build harness) (sc/script observe! gate)) :log (atom {})
     :observed observed :trace trace :gate gate :stopping? (atom false)}))

(defn- ^{:stratum 0} trace-claim
  [trace {:launch/keys [run-id claim!] :as launch}]
  (assoc launch :launch/claim!
         (fn []
           (let [answer (claim!)]
             (swap! trace update run-id (fnil conj []) :claim)
             answer))))

(defn- ^{:stratum 0} stopped
  [{:keys [runner stopping? gate]}]
  (when (compare-and-set! stopping? false true)
    (try+ (sc/answered #(port/shutdown! runner))
          (catch [:type ::sc/silent] _
            (deliver gate true)
            ::shutdown-timeout))))

(defn- ^{:stratum 0} finished [log ns] (every? #(<= 2 (count (get @log %))) ns))

(defn- ^{:stratum 0} once-per-run [ids] (zipmap (map sc/id ids) (repeat 1)))

(defn- ^{:stratum 0} start-result [answer]
  (if (anomaly/anomaly? answer) (anomaly/subtype answer) (:job-runner/run-id answer)))

(defn- ^{:stratum 0} in-turn
  "Start `(launch-of n)` for each n, each once the one before it has logged
   `entries` calls. The answers, in order."
  [runner log entries launch-of ns]
  (mapv (fn [n]
          (let [answer (sc/answered #(port/start! runner (launch-of n)))]
            (sc/eventually log #(<= entries (count (get @log n))))
            answer))
        ns))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} release-after-failure!
  [{:keys [gate] :as scenario} ^Throwable failure]
  (deliver gate true)
  (try+ (stopped scenario)
        (catch Object _
          (let [cleanup-failure (:throwable &throw-context)]
            (when-not (identical? failure cleanup-failure)
              (.addSuppressed failure cleanup-failure))))))

(defn- ^{:stratum 1} run-checks [_ {:keys [runner log observed trace] :as scenario}]
  (let [workflows (zipmap (range 1 6) ["completes" "fails" "cancels" "throws" "unknown"])
        launch-of #(trace-claim trace (sc/launch log % (workflows %) :holds))
        answers (in-turn runner log 2 launch-of (range 1 6))]
    [(sc/check :shutdown/after-every-run-ends-names-nothing sc/nothing-left (stopped scenario))
     (sc/check :start/answers-the-run-id (mapv #(hash-map :job-runner/run-id (sc/id %)) (range 1 6)) answers)
     (sc/check :run/claims-then-finishes-once-with-the-outcome
               (zipmap (range 1 6) (map #(vector :claim %) [:completed :failed :cancelled :failed :failed])) @log)
     (sc/check :run/runs-under-the-run-id-with-the-inputs
               [(zipmap (map #(vector (sc/id %) {"n" %}) (range 1 5)) (repeat 1))
                (assoc (zipmap (map sc/id (range 1 5)) (repeat [:claim :work])) (sc/id 5) [:claim])]
               [(frequencies @observed) @trace])]))

(defn- ^{:stratum 1} claim-checks
  [{:keys [concurrency]} {:keys [runner log observed gate] :as scenario}]
  (let [queued 4
        unheld [1 2 3]
        held (range (inc queued) (+ queued 1 concurrency))
        unheld-answers (in-turn runner log 1 #(sc/launch log % "completes" ({1 :refuses 2 :throws 3 :answers-nil} %)) unheld)
        held-answers (in-turn runner log 1 #(sc/launch log % "blocks" :holds) held)
        queued-answer (sc/answered #(port/start! runner (sc/launch log queued "completes" :answers-false)))]
    (deliver gate true)
    (sc/eventually log #(and (finished log held) (@log queued)))
    [(sc/check :claim/unheld-claim-runs-nothing-and-ends
               [sc/nothing-left (zipmap (range 1 5) (repeat [:claim]))
                (set (map #(vector (sc/id %) {"n" %}) held))
                (mapv sc/id (concat unheld held [queued]))]
               [(stopped scenario) (select-keys @log (range 1 5)) (set @observed)
                (mapv start-result (concat unheld-answers held-answers [queued-answer]))])]))

(defn- ^{:stratum 1} capacity-checks [{:keys [capacity concurrency]} {:keys [runner log gate observed] :as scenario}]
  (let [launch #(sc/launch log % "blocks" :holds)
        start #(sc/answered (fn [] (port/start! runner (launch %))))
        ids (range 1 (inc capacity))
        first-queued (inc concurrency)
        [first-answer] (in-turn runner log 1 launch [1])
        early-duplicate (start 1)
        taken (in-turn runner log 1 launch (range 2 first-queued))
        queued-answer (start first-queued)
        queued-duplicate (start first-queued)
        queued (mapv start (range (inc first-queued) (inc capacity)))
        held (concat [first-answer] taken [queued-answer] queued)
        over (start (inc capacity))
        duplicates [early-duplicate queued-duplicate (start 1) (start capacity)]
        _ (deliver gate true)
        _ (sc/eventually log #(finished log ids))
        shutdown (stopped scenario)]
    [(sc/check :start/past-capacity-is-refused-and-never-claimed
               [(repeat capacity false) :anomalies.job-runner/queue-full nil (once-per-run ids)]
               [(map anomaly/anomaly? held) (anomaly/subtype over) (get @log (inc capacity))
                (frequencies (map first @observed))])
     (sc/check :start/a-queued-or-running-run-is-refused-and-runs-once
               [(repeat 4 :anomalies.job-runner/already-started) (repeat capacity [:claim :completed]) sc/nothing-left]
               [(map anomaly/subtype duplicates) (mapv @log ids) shutdown])]))

(defn- ^{:stratum 1} shutdown-checks
  [{:keys [concurrency]} {:keys [runner log gate observed] :as scenario}]
  (let [taken (range 1 (inc concurrency))
        queued (inc concurrency)
        taken-answers (in-turn runner log 1 #(sc/launch log % "blocks" :holds) taken)
        queued-answer (sc/answered #(port/start! runner (sc/launch log queued "blocks" :holds)))
        shutdown (stopped scenario)
        at-stop @log
        after (sc/answered #(port/start! runner (sc/launch log (inc queued) "completes" :holds)))]
    (deliver gate true)
    (sc/eventually log #(finished log taken))
    [(sc/check :shutdown/drops-queued-and-names-unfinished
               [(mapv sc/id (concat taken [queued]))
                {:job-runner/dropped #{(sc/id queued)} :job-runner/unfinished (set (map sc/id taken))}]
               [(mapv start-result (conj taken-answers queued-answer)) shutdown])
     (sc/check :shutdown/leaves-taken-runs-claimed-without-an-outcome (zipmap taken (repeat [:claim])) at-stop)
     (sc/check :shutdown/refuses-new-starts :anomalies.job-runner/shut-down (anomaly/subtype after))
     (sc/check :shutdown/taken-runs-still-record-their-outcome
               (zipmap taken (repeat [:claim :completed])) (select-keys @log taken))
     (sc/check :shutdown/dropped-and-refused-runs-never-claimed
               [nil nil (once-per-run taken)]
               [(get @log queued) (get @log (inc queued)) (frequencies (map first @observed))])]))

(defn- ^{:stratum 1} duplicate-checks
  [_ {:keys [runner log gate observed] :as scenario}]
  (let [number sc/simultaneous-run
        launch (sc/launch log number "blocks" :holds)
        answers (sc/paired-starts #(port/start! runner launch))]
    (deliver gate true)
    (sc/eventually log #(finished log [number]))
    (let [shutdown (stopped scenario)]
      [(sc/check :start/concurrent-duplicate-is-refused
                 [{(sc/id number) 1 :anomalies.job-runner/already-started 1}
                  [:claim :completed] (once-per-run [number]) sc/nothing-left]
                 [(frequencies (map start-result answers)) (get @log number)
                  (frequencies (map first @observed)) shutdown])])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-adapter
  "Each group's checks on a fresh runner, then `:start/answers-at-once`,
   naming the groups a `start!` left waiting. Each group's gate is
   delivered when it ends, so no workflow is left blocked."
  [harness]
  (let [groups [[:run run-checks] [:claim claim-checks] [:capacity capacity-checks] [:shutdown shutdown-checks]
                [:duplicate duplicate-checks]]
        results (mapv (fn [[group-id checks]]
                        (let [scenario (fresh harness)]
                          (try+ {:checks (checks harness scenario)}
                                (catch [:type ::sc/silent] _
                                  (deliver (:gate scenario) true)
                                  (stopped scenario)
                                  {:silent group-id})
                                (catch Object _
                                  (release-after-failure! scenario (:throwable &throw-context))
                                  (throw+))
                                (finally (deliver (:gate scenario) true)))))
                      groups)]
    (into [(sc/check :start/answers-at-once [] (into [] (keep :silent) results))] (mapcat :checks) results)))

(comment
  (check-adapter {:build (fn [_] nil) :concurrency 1 :capacity 2}))
