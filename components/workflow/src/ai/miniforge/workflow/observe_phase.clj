;; Copyright 2025 miniforge.ai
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
(ns ai.miniforge.workflow.observe-phase
  "N2 Observe phase: autonomous PR monitoring after release.

   Wires the PR monitor loop into the workflow execution pipeline.
   After the Release phase creates a PR, the Observe phase starts
   the monitor loop and runs until the PR is merged, abandoned,
   or budget exhausted.

   This is the N2 §7 implementation. The Observe phase is the final
   phase of the standard SDLC workflow: plan → implement → verify →
   review → release → observe."
  (:require [ai.miniforge.logging.interface :as log]
            [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.phase.interface.gate :as phase-gate]
            [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.observe-phase.config :as config]
            [ai.miniforge.workflow.observe-phase.worklist :as worklist]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-config
  "Default Observe phase configuration loaded from EDN."
  (:observe/phase-defaults (config/load-observe-phase-config)))

(defn- ^{:stratum 0} resolve-pr-infos
  "Resolve the PR(s) to observe from the execution context. Returns a vector
   of pr-info maps, or nil when there is nothing to observe.

   DAG runs populate `[:execution/dag-pr-infos]`. For a single-PR run, the PR
   info is read via `response/release-pr-info` from the one canonical location
   (the release phase-result's `[:result :output :workflow/pr-info]`) — the
   same accessor `dag-orchestrator/extract-pr-info-from-result` uses. (An
   earlier shallow `[:release :pr-info]` read and a `[:metrics :release
   :pr-info]` fallback are both gone — observe used to see nil and skip, so a
   single-PR dogfood opened its PR and exited without ever monitoring it.)"
  [ctx]
  (let [dag-prs (get-in ctx [:execution/dag-pr-infos])]
    (cond
      (seq dag-prs) (vec dag-prs)
      :else (when-let [pr-info (response/release-pr-info
                                (get-in ctx [:execution/phase-results :release]))]
              [pr-info]))))

(defn- ^{:stratum 0} pr-infos->pr-numbers
  [pr-infos]
  (into #{}
        (keep (fn [pr-info]
                (some #(get pr-info %) [:pr/number :pr-number :pr/id])))
        pr-infos))

(defn- ^{:stratum 0} make-skip-result
  [ctx start-time reason]
  (-> ctx
      (assoc-in [:phase :name] :observe)
      (assoc-in [:phase :started-at] start-time)
      (assoc-in [:phase :status] :completed)
      (assoc-in [:phase :result]
                (response/success {:observe/status :skipped
                                   :observe/reason reason}))))

(defn ^{:stratum 0} leave-observe
  "Post-processing for Observe phase. Records evidence and duration metrics."
  [ctx]
  (let [start-time (get-in ctx [:phase :started-at] (System/currentTimeMillis))
        end-time (System/currentTimeMillis)
        duration-ms (- end-time start-time)]
    (-> ctx
        (assoc-in [:phase :ended-at] end-time)
        (assoc-in [:phase :duration-ms] duration-ms)
        (assoc-in [:metrics :observe :duration-ms] duration-ms)
        (cond-> (phase-gate/gate-failed? (:phase ctx)) (assoc-in [:phase :status] :failed))
        (phase-gate/count-completed :observe)
        (update-in [:execution/metrics :duration-ms] (fnil + 0) duration-ms))))

(defn ^{:stratum 0} error-observe
  "Handle Observe phase errors. Observe is single-shot (fails on first
   error) and historically never honored `:on-fail`. Pass
   `default-budget = 0` and `redirect? = false` to preserve that
   semantics."
  [ctx ex]
  (phase/handle-error ctx ex 0 false))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} enter-observe
  "Execute the Observe phase.

   Reads PR info from context (set by Release phase) and starts the PR
   monitor loop on a DETACHED future, then returns immediately with
   `:observe/status :monitoring`. The monitor watches only the run's own
   PRs: their numbers go into the monitor config as `:pr-numbers`. It
   polls until a terminal condition (all merged, budget exhausted, closed
   externally, or no open PRs) — but that can take up to :abandon-after-hours,
   so it must not block the workflow thread. The future is exposed on ctx at
   `:execution/pr-monitor-future` for a long-lived deployment to await or
   cancel; a one-shot run completes the SDLC and exits.

   Before detaching the monitor future, the PR worklist is persisted to
   disk (best-effort). This enables resume across process restarts without
   holding state in memory.

   Skips (status :skipped) when: there are no PRs to observe, all pr-infos
   lack an extractable PR number, or no self-author can be resolved.

   pr-lifecycle is a direct dependency of the workflow component."
  [ctx]
  (let [pr-infos   (resolve-pr-infos ctx)
        start-time (System/currentTimeMillis)
        pr-numbers (pr-infos->pr-numbers pr-infos)]
    (cond
      (empty? pr-infos)
      ;; No PRs to observe — skip phase. :started-at lets the lifecycle run
      ;; the :leave handler, which reads the gate outcome.
      (make-skip-result ctx start-time (messages/t :observe/no-prs))

      (empty? pr-numbers)
      ;; Without numbers the monitor would watch every open PR by the author.
      (make-skip-result ctx start-time (messages/t :observe/no-pr-numbers))

      :else
      (let [logger        (get-in ctx [:execution/logger])
            generate-fn   (get-in ctx [:execution/generate-fn])
            event-bus     (get-in ctx [:execution/event-bus])
            monitor-config (-> (config/resolve-monitor-config ctx logger generate-fn event-bus)
                               (assoc :pr-numbers pr-numbers))
            self-author   (:self-author monitor-config)]
        (if (str/blank? self-author)
          ;; Without a self-author the classifier cannot skip the monitor's own comments.
          (make-skip-result ctx start-time (messages/t :observe/no-self-author))
          (let [monitor       (pr-lifecycle/create-pr-monitor monitor-config)
               ;; Persist the worklist before detaching the future so a
               ;; process restart can resume monitoring without re-running
               ;; the full SDLC. Best-effort — failure is logged but the
               ;; in-process monitor continues regardless. try-persist-worklist!
               ;; enforces its own never-throws contract via try+.
                _             (worklist/try-persist-worklist! monitor-config pr-infos logger)
               ;; Run the monitor OFF the workflow thread. The PR-monitor loop
               ;; polls for up to :abandon-after-hours (72h by default), so a
               ;; synchronous call stalls the workflow at :observe for days and
               ;; the SDLC never reaches :done — on a dogfood/CI run that reads
               ;; as a hang (the loop sits in a 60s Thread/sleep at 0% CPU).
               ;; Detach it: the workflow completes immediately and the monitor
               ;; runs out-of-band for as long as the host process lives. The
               ;; future is exposed on ctx so a long-lived deployment can
               ;; await/cancel it; a one-shot run exits and the daemon work
               ;; stops with it. (pr-lifecycle documents this same
               ;; `(future (run-pr-monitor-loop ...))` pattern.)
                monitor-future (future
                                 (try
                                   (pr-lifecycle/run-pr-monitor-loop monitor self-author)
                                   (catch Throwable t
                                     (when logger
                                       (log/error logger :observe :observe/monitor-failed
                                                  {:message (ex-message t)}))
                                     {:observe/monitor-error (ex-message t)})))
                result-data {:observe/status :monitoring
                             :observe/prs-monitored (count pr-numbers)
                             :observe/monitor-detached? true}]
            (when logger
              (log/info logger :observe :observe/monitor-detached
                        {:data {:prs-monitored (count pr-numbers)
                                :self-author self-author}}))
            (-> ctx
                (assoc-in [:phase :name] :observe)
                (assoc-in [:phase :started-at] start-time)
                (assoc-in [:phase :status] :completed)
                (assoc-in [:phase :result] (response/success result-data))
                (assoc :execution/pr-monitor-future monitor-future))))))))

;------------------------------------------------------------------------------ Layer 2

;; Registry method
(defmethod ^{:stratum 2} phase/get-phase-interceptor-method :observe
  [config]
  (let [merged (phase/merge-with-defaults config)]
    {:name ::observe
     :config merged
     :enter (fn [ctx]
              (enter-observe (assoc ctx :phase-config merged)))
     :leave leave-observe
     :error error-observe}))

;; Register defaults on load
(phase/register-phase-defaults! :observe default-config)

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Get interceptor
  (phase/get-phase-interceptor-method {:phase :observe})

  ;; Check defaults
  (phase/phase-defaults :observe)

  ;; Typical execution context keys the Observe phase reads:
  ;; :execution/dag-pr-infos — vector of PR info maps from Release phase
  ;; :execution/logger — structured logger
  ;; :execution/worktree-path — git repo path
  ;; :execution/generate-fn — LLM generation function
  ;; :execution/event-bus — PR lifecycle event bus
  ;; :execution/self-author — miniforge's GitHub login
  ;; :config :pr-monitor/* — monitor config overrides

  :leave-this-here)
