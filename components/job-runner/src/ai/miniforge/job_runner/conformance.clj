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
  "Checks every job runner adapter must pass, returned as data so that an
   adapter outside this repo, such as the environment-backed runner
   (#2510), runs them from its own tests. Every check goes through the
   port. See `interface/check-adapter`.

   No check races launches against the capacity of a runner whose `start!`
   counts its running and queued launches: a check starts launches one at a
   time, or holds the runs it starts on a gate. The check that a launch
   dropped or refused at shutdown is never claimed reads the log once,
   after the taken runs end; an adapter that claimed such a launch later
   still would pass it. So would one that interrupted its runs after
   `shutdown!` returned."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner.conformance-scenario :as sc]
   [ai.miniforge.job-runner.port :as port]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fresh
  "A runner `harness` builds from the scenario's script, with the call log,
   the observed starts and the gate its blocking workflow waits on."
  [harness]
  (let [observed (atom []) gate (promise)]
    {:runner ((:build harness) (sc/script observed gate)) :log (atom {}) :observed observed :gate gate}))

(defn- ^{:stratum 0} finished [log ns] (every? #(<= 2 (count (get @log %))) ns))

(defn- ^{:stratum 0} in-turn
  "Start `(launch-of n)` for each n, each once the one before it has logged
   `entries` calls, so that at most two are in the runner at once. The
   answers, in order."
  [runner log entries launch-of ns]
  (mapv (fn [n]
          (let [answer (port/start! runner (launch-of n))]
            (sc/eventually log #(<= entries (count (get @log n))))
            answer))
        ns))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-checks [harness]
  (let [{:keys [runner log observed]} (fresh harness)
        workflows (zipmap (range 1 6) ["completes" "fails" "cancels" "throws" "unknown"])
        answers (in-turn runner log 2 #(sc/launch log % (workflows %) :holds) (range 1 6))]
    [(sc/check :shutdown/after-every-run-ends-names-nothing sc/nothing-left (port/shutdown! runner))
     (sc/check :start/answers-the-run-id (mapv #(hash-map :job-runner/run-id (sc/id %)) (range 1 6)) answers)
     (sc/check :run/claims-then-finishes-once-with-the-outcome
               (zipmap (range 1 6) (map #(vector :claim %) [:completed :failed :cancelled :failed :failed])) @log)
     (sc/check :run/runs-under-the-run-id-with-the-inputs
               (zipmap (map #(vector (sc/id %) {"n" %}) (range 1 5)) (repeat 1)) (frequencies @observed))]))

(defn- ^{:stratum 1} claim-checks
  "Launches whose claims do not hold, three on a free thread and one taken
   from the queue behind runs held on the gate."
  [{:keys [concurrency] :as harness}]
  (let [{:keys [runner log observed gate]} (fresh harness)
        queued 4
        held (range (inc queued) (+ queued 1 concurrency))]
    (in-turn runner log 1 #(sc/launch log % "completes" ({1 :refuses 2 :throws 3 :answers-nil} %)) [1 2 3])
    (doseq [n held] (port/start! runner (sc/launch log n "blocks" :holds)))
    (sc/eventually log #(every? @log held))
    (port/start! runner (sc/launch log queued "completes" :answers-false))
    (deliver gate true)
    (sc/eventually log #(and (finished log held) (@log queued)))
    [(sc/check :claim/unheld-claim-runs-nothing-and-ends
               [sc/nothing-left (zipmap (range 1 5) (repeat [:claim])) (set (map #(vector (sc/id %) {"n" %}) held))]
               [(port/shutdown! runner) (select-keys @log (range 1 5)) (set @observed)])]))

(defn- ^{:stratum 1} capacity-checks [{:keys [capacity] :as harness}]
  (let [{:keys [runner log gate]} (fresh harness)
        held (mapv #(port/start! runner (sc/launch log % "blocks" :holds)) (range 1 (inc capacity)))
        over (port/start! runner (sc/launch log (inc capacity) "blocks" :holds))
        again (mapv #(port/start! runner (sc/launch log % "blocks" :holds)) [1 capacity])
        _ (deliver gate true)
        _ (sc/eventually log #(finished log (range 1 (inc capacity))))
        stopped (port/shutdown! runner)]
    [(sc/check :start/past-capacity-is-refused-and-never-claimed
               [(repeat capacity false) :anomalies.job-runner/queue-full nil]
               [(map anomaly/anomaly? held) (anomaly/subtype over) (get @log (inc capacity))])
     (sc/check :start/a-queued-or-running-run-is-refused-and-runs-once
               [(repeat 2 :anomalies.job-runner/already-started) [:claim :completed] [:claim :completed]
                sc/nothing-left]
               [(map anomaly/subtype again) (get @log 1) (get @log capacity) stopped])]))

(defn- ^{:stratum 1} shutdown-checks [{:keys [concurrency] :as harness}]
  (let [{:keys [runner log gate]} (fresh harness)
        taken (range 1 (inc concurrency))
        queued (inc concurrency)]
    (doseq [n (concat taken [queued])] (port/start! runner (sc/launch log n "blocks" :holds)))
    (sc/eventually log #(= (set taken) (set (keys @log))))
    (let [stopped (port/shutdown! runner)
          at-stop @log
          after (port/start! runner (sc/launch log (inc queued) "completes" :holds))]
      (deliver gate true)
      (sc/eventually log #(finished log taken))
      [(sc/check :shutdown/drops-queued-and-names-unfinished
                 {:job-runner/dropped #{(sc/id queued)} :job-runner/unfinished (set (map sc/id taken))} stopped)
       (sc/check :shutdown/leaves-taken-runs-claimed-without-an-outcome (zipmap taken (repeat [:claim])) at-stop)
       (sc/check :shutdown/refuses-new-starts :anomalies.job-runner/shut-down (anomaly/subtype after))
       (sc/check :shutdown/taken-runs-still-record-their-outcome
                 (zipmap taken (repeat [:claim :completed])) (select-keys @log taken))
       (sc/check :shutdown/dropped-and-refused-runs-never-claimed
                 [nil nil] [(get @log queued) (get @log (inc queued))])])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-adapter [harness]
  (into [] cat [(run-checks harness) (claim-checks harness) (capacity-checks harness) (shutdown-checks harness)]))

(comment
  (check-adapter {:build (fn [_] nil) :concurrency 1 :capacity 2}))
