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
(ns ai.miniforge.workflow.trigger
  "Event-driven workflow triggers.

   Subscribes to event streams and fires workflows or chains
   when matching events occur."
  (:require [ai.miniforge.event-stream.interface :as event-stream]
            [ai.miniforge.workflow.loader :as loader]
            [ai.miniforge.workflow.runner :as runner]
            [ai.miniforge.workflow.trigger-defaults :as defaults]
            [ai.miniforge.workflow.trigger-match :as match]
            [clojure.edn]
            [slingshot.slingshot :refer [throw+ try+]])
  (:import [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

;; Configuration loading
(defn ^{:stratum 0} load-trigger-config
  "Load trigger configuration from an EDN file.
   Returns {:triggers [trigger-rule...]}."
  [path]
  (clojure.edn/read-string (slurp path)))

;; Trigger execution
(defn ^{:stratum 0} fire-workflow
  "Load and run a workflow from a trigger's run-spec. When `opts` holds
   :prepare-run-opts, a (fn [workflow opts]), the run gets the options it
   returns for the loaded workflow; if it throws, the run does not start.
   When `opts` holds :release-run-opts, a (fn [run-opts]), it is called
   with the options the run got once the run ends, however it ends, so
   what :prepare-run-opts opened for the run is closed with it.
   When loading, preparing, running or releasing throws and `opts` holds
   :on-run-failure, a (fn [run-spec throwable]), it is called instead of
   the throw ending unseen in the run's future. Returns nil: nothing reads
   a run's result, and a finished future would keep it."
  [run-spec input opts load-wf run-pipeline]
  (let [{:keys [workflow-id version] :or {version :latest}} run-spec
        {:keys [prepare-run-opts release-run-opts on-run-failure]} opts
        opts (dissoc opts :prepare-run-opts :release-run-opts :on-run-failure)]
    (try+
      (let [workflow (:workflow (load-wf workflow-id version opts))
            run-opts (if prepare-run-opts (prepare-run-opts workflow opts) opts)]
        (try+
          (run-pipeline workflow input run-opts)
          (finally
            (when release-run-opts (release-run-opts run-opts)))))
      (catch Object _
        (if on-run-failure
          (on-run-failure run-spec (:throwable &throw-context))
          (throw+))))
    nil))

(defn ^{:stratum 0} new-run
  "A run of `run-spec` that has not begun. Its :state goes from :pending
   to :running when its body begins, or to :cancelled when the trigger
   stops first; its :done is delivered once it can no longer be running."
  [run-spec]
  {:run-spec run-spec
   :state (atom :pending)
   :done (promise)})

(defn ^{:stratum 0} run-once!
  "Call `body` as `run` unless stopping the trigger claimed the run
   first, and deliver the run's :done when body ends, however it ends."
  [{:keys [state done]} body]
  (when (compare-and-set! state :pending :running)
    (try+
      (body)
      (finally (deliver done true)))))

(defn ^{:stratum 0} cancel-run!
  "Stop `run`. One that has not begun never will and is done now; one
   that has is interrupted and is done when its body ends."
  [{:keys [state done] run-future :future}]
  (when (compare-and-set! state :pending :cancelled)
    (deliver done true))
  (future-cancel run-future))

(defn ^{:stratum 0} run-finished?
  "True once `run` can no longer be running."
  [{:keys [done]}]
  (realized? done))

(defn ^{:stratum 0} await-run
  "Wait for `run` to end until `deadline` (a System/nanoTime value).
   Returns its run-spec when it is still running then, else nil."
  [deadline {:keys [done run-spec]}]
  (let [left-ms (.toMillis TimeUnit/NANOSECONDS (max 0 (- deadline (System/nanoTime))))]
    (when-not (deref done left-ms false) run-spec)))

(defn ^{:stratum 0} stop-trigger!
  "Stop an event trigger: unsubscribe, cancel its runs and wait a bounded
   time for those already running to end. Returns the run-specs of runs
   still running when the wait ended."
  [{:keys [stop-fn]}]
  (when stop-fn (stop-fn)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} handle-trigger-event
  "Process a single event against all trigger rules, firing matching
   workflows. Finished runs leave `runs-atom` as each new run joins it,
   so a long-lived trigger does not hold one future per run it started."
  [triggers opts runs-atom load-wf run-pipeline event]
  (doseq [trigger triggers]
    (when (match/matches-trigger? trigger event)
      (let [input    (or (match/extract-input trigger event) {})
            run-spec (:run trigger)
            run      (new-run run-spec)
            body     (partial fire-workflow run-spec input opts load-wf run-pipeline)
            f        (future (run-once! run body))]
        (swap! runs-atom #(conj (filterv (complement run-finished?) %) (assoc run :future f)))))))

(defn ^{:stratum 1} stop-runs!
  "Cancel every run in `runs-atom`, then wait up to the configured
   run-stop-timeout-ms for those already running to end: a cancelled
   future reports done at once while its body may still be releasing a
   worktree or closing its artifact store. Returns the run-specs of runs
   still running when the wait ended."
  [runs-atom]
  (let [[runs] (reset-vals! runs-atom [])
        deadline (+ (System/nanoTime) (.toNanos TimeUnit/MILLISECONDS (defaults/run-stop-timeout-ms)))]
    (run! cancel-run! runs)
    (into [] (keep (partial await-run deadline)) runs)))

;------------------------------------------------------------------------------ Layer 2

;; Trigger lifecycle
(defn ^{:stratum 2} create-event-trigger
  "Create an event trigger that subscribes to an event stream.

   Arguments:
   - stream: Event stream to subscribe to
   - trigger-config: {:triggers [{:on :event/type :match {...} :run {...}}]}
   - opts: Options map, passed to workflow execution. An optional
     :prepare-run-opts (fn [workflow opts]) returns the options for one
     run of the loaded workflow, and an optional :release-run-opts
     (fn [run-opts]) is called with them when that run ends (see
     `fire-workflow`).

   Returns {:subscriber-id keyword, :stop-fn (fn [])}; stop-fn returns
   what stop-runs! returns."
  [stream trigger-config opts]
  (let [triggers     (:triggers trigger-config)
        runs-atom    (atom [])
        run-pipeline runner/run-pipeline
        load-wf      loader/load-workflow
        sub-id       :event-trigger]
    (event-stream/subscribe!
      stream
      sub-id
      (partial handle-trigger-event triggers opts runs-atom load-wf run-pipeline))
    {:subscriber-id sub-id
     :stop-fn       #(do (event-stream/unsubscribe! stream sub-id)
                         (stop-runs! runs-atom))}))
