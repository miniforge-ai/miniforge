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
            [ai.miniforge.workflow.context :as context]
            [ai.miniforge.workflow.loader :as loader]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.runner :as runner]
            [ai.miniforge.workflow.trigger-defaults :as defaults]
            [ai.miniforge.workflow.trigger-match :as match]
            [clojure.edn]
            [clojure.string :as str]
            [slingshot.slingshot :refer [throw+ try+]])
  (:import [clojure.lang Agent]
           [java.util.concurrent FutureTask TimeUnit]))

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
   When `opts` holds :on-run-failure, a (fn [run-spec throwable]), it is
   called once when loading, preparing, running or releasing throws,
   instead of the throw ending unseen in the run's future, and when the
   run returns a context `context/run-outcome` classes :failed, as the
   runner's execution boundary does when a phase throws. For that context
   the throwable is an ex-info whose message joins the messages of its
   :execution/errors and whose data holds its id, status and errors.
   Returns nil: nothing reads a run's result, and a finished future would
   keep it."
  [run-spec input opts load-wf run-pipeline]
  (let [{:keys [workflow-id version] :or {version :latest}} run-spec
        {:keys [prepare-run-opts release-run-opts on-run-failure]} opts
        opts (dissoc opts :prepare-run-opts :release-run-opts :on-run-failure)
        failure (try+
                  (let [workflow (:workflow (load-wf workflow-id version opts))
                        run-opts (if prepare-run-opts (prepare-run-opts workflow opts) opts)
                        result (try+
                                 (run-pipeline workflow input run-opts)
                                 (finally
                                   (when release-run-opts (release-run-opts run-opts))))
                        errors (:execution/errors result)]
                    (when (= :failed (context/run-outcome result))
                      (ex-info (if (seq errors)
                                 (str/join "; " (map #(or (:message %) (str %)) errors))
                                 (messages/t :status/failed))
                               (select-keys result [:execution/id :execution/status :execution/errors]))))
                  (catch Object _
                    (if on-run-failure (:throwable &throw-context) (throw+))))]
    (when (and failure on-run-failure)
      (on-run-failure run-spec failure))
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

(defn ^{:stratum 0} admit-run
  "`runs`, a trigger's {:open? :runs}, with `run` added to its :runs while
   it is open, else unchanged. Runs whose :done is delivered leave as
   `run` joins, so a long-lived trigger does not hold one future per run
   it started."
  [{:keys [open?] :as runs} run]
  (cond-> runs
    open? (update :runs #(conj (into [] (remove (comp realized? :done)) %) run))))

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
   workflows. Each run joins `runs-atom` (see `admit-run`) in the same
   step that checks the trigger still admits runs, and its task is
   submitted only once it has joined, so stop-runs! takes every run that
   has begun and not ended. A run refused because the trigger stopped is
   cancelled and never begins. Its task conveys this thread's bindings,
   as `future` does, and runs on `future`'s executor."
  [triggers opts runs-atom load-wf run-pipeline event]
  (doseq [trigger triggers]
    (when (match/matches-trigger? trigger event)
      (let [input    (or (match/extract-input trigger event) {})
            run-spec (:run trigger)
            pending  (new-run run-spec)
            body     (partial fire-workflow run-spec input opts load-wf run-pipeline)
            run      (assoc pending :future (FutureTask. ^Callable (bound-fn* #(run-once! pending body))))
            [{:keys [open?]}] (swap-vals! runs-atom admit-run run)]
        (if open?
          (.execute Agent/soloExecutor ^Runnable (:future run))
          (cancel-run! run))))))

(defn ^{:stratum 1} stop-runs!
  "Stop `runs-atom` admitting runs and take the runs in it, in one step,
   then cancel each and wait up to `stop-timeout-ms` for
   those already running to end: a cancelled future reports done at once
   while its body may still be releasing a worktree or closing its
   artifact store. Returns the run-specs of runs still running when the
   wait ended."
  [runs-atom stop-timeout-ms]
  (let [[{:keys [runs]}] (reset-vals! runs-atom {:open? false :runs []})
        deadline (+ (System/nanoTime) (.toNanos TimeUnit/MILLISECONDS stop-timeout-ms))]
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
     run of the loaded workflow, an optional :release-run-opts
     (fn [run-opts]) is called with them when that run ends, and an
     optional :on-run-failure (fn [run-spec throwable]) is called when a
     run throws or returns a failed context (see `fire-workflow`).

   Reads the trigger defaults before it subscribes: a defaults file that
   fails its schema throws its :invalid-input anomaly here, not at the stop.
   Returns {:subscriber-id keyword, :stop-fn (fn [])}; stop-fn returns
   what stop-runs! returns."
  [stream trigger-config opts]
  (let [stop-timeout-ms (defaults/run-stop-timeout-ms (defaults/load-defaults))
        triggers     (:triggers trigger-config)
        runs-atom    (atom {:open? true :runs []})
        run-pipeline runner/run-pipeline
        load-wf      loader/load-workflow
        sub-id       :event-trigger]
    (event-stream/subscribe!
      stream
      sub-id
      (partial handle-trigger-event triggers opts runs-atom load-wf run-pipeline))
    {:subscriber-id sub-id
     :stop-fn       #(do (event-stream/unsubscribe! stream sub-id)
                         (stop-runs! runs-atom stop-timeout-ms))}))
