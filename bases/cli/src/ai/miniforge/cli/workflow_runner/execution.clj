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
(ns ai.miniforge.cli.workflow-runner.execution
  "Pipeline execution wrappers: artifact-store lifecycle, the plain
   pipeline invocation, and the event-publishing execution path used by
   spec-driven runs (completion/failure events, sandbox cleanup).
   Split out of `ai.miniforge.cli.workflow-runner` (rule 210: the
   parent namespace measured 10 real layers, max 3; each concern moves
   to its own layer-coherent file)."
  (:require
   [ai.miniforge.artifact.interface :as artifact]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.workflow-runner.display :as display]
   [ai.miniforge.cli.workflow-runner.lifecycle :as lifecycle]
   [ai.miniforge.failure-classifier.interface :as failure-classifier]
   [ai.miniforge.llm.interface :as llm]
   [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} create-artifact-store [quiet]
  (try
    (artifact/create-transit-store)
    (catch Exception _e
      (when-not quiet
        (println (display/colorize :yellow (messages/t :workflow-runner/artifact-store-warning))))
      nil)))

(defn ^{:stratum 0} close-artifact-store
  "Close the store. When it reports writes it could not finish or index
   (close-store returns false), warn on stderr: stdout may carry the
   run's JSON output."
  [artifact-store]
  (when artifact-store
    (try
      (when (false? (artifact/close-store artifact-store))
        (binding [*out* *err*]
          (println (display/colorize :yellow (messages/t :workflow-runner/artifact-store-close-warning)))))
      (catch Exception _))))

(defn- ^{:stratum 0} sandbox-failure-result
  "Workflow result for a sandbox that never came up.

   Speaks the same `:execution/*` vocabulary as the pipeline's own
   results, so `phase/succeeded?`, `display/print-result` and
   `lifecycle/publish-completion-event` classify and render it like any
   other workflow failure instead of seeing a statusless map."
  [sandbox-error]
  (let [error (:error sandbox-error)]
    {:execution/status :failed
     :execution/errors [{:type :sandbox-setup-failed
                         :message (or (:message error) (str error))}]}))

(def ^{:stratum 0} ^:private interruption-class-names
  "Exception classes that mean the run's thread was interrupted, so the run
   was cancelled. An interrupted NIO channel operation, such as taking the
   run-owner lock, throws `ClosedByInterruptException` instead of
   `InterruptedException`. The lock throws an anomaly that keeps either
   class's name under `[:anomaly/data :anomaly/ex-class]`."
  #{"java.lang.InterruptedException" "java.nio.channels.ClosedByInterruptException"})

(defn ^{:stratum 0} execute-workflow-pipeline [run-pipeline workflow input callbacks artifact-store event-stream]
  (-> callbacks
      (cond-> artifact-store (assoc :artifact-store artifact-store))
      (cond-> event-stream (assoc :event-stream event-stream))
      (->> (run-pipeline workflow input))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} thrown-failure-class
  "The canonical failure class (N1 §5.3.3) of a run that threw THROWN,
   carried by THROWABLE. Nil when the run was interrupted: THROWABLE or a
   cause in its chain is an interruption, or THROWN is an anomaly made
   from one. The run was then cancelled, and N3 §3.21 says consumers that
   count failures must not count a cancellation. Otherwise a thrown
   anomaly's type, subtype and category decide first, then the exception's
   class and message, as they do for the workflow runner's own failed
   event. The class is the one an anomaly made from an exception
   preserved, not the wrapper `throw+` throws it in."
  [thrown throwable]
  (when-not (or (some #(or (instance? InterruptedException %)
                           (contains? interruption-class-names (.getName (class %))))
                      (take-while some? (iterate ex-cause throwable)))
                (contains? interruption-class-names (get-in thrown [:anomaly/data :anomaly/ex-class])))
    (failure-classifier/classify
     (cond-> {:exception/class (or (get-in thrown [:anomaly/data :anomaly/ex-class])
                                   (:anomaly/ex-class thrown)
                                   (str (type throwable)))
              :error/message (ex-message throwable)}
       (map? thrown) (merge (select-keys thrown [:anomaly/type :anomaly/subtype :anomaly/category]))
       (:anomaly/message thrown) (assoc :error/message (:anomaly/message thrown))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute-with-events [{:keys [run-pipeline workflow workflow-input context artifact-store
                                                 event-stream workflow-id sandbox-cleanup opts
                                                 usage-ledger]}]
  (let [completed? (atom false)]
    (try+
      (if-let [sandbox-error (:sandbox-error context)]
        ;; Workflow selection may already have called the LLM.
        (let [result (cond-> (sandbox-failure-result sandbox-error)
                       usage-ledger (assoc :execution/llm-usage (llm/usage-totals usage-ledger)))]
          (lifecycle/publish-completion-event event-stream workflow-id result)
          (reset! completed? true)
          (display/print-result result opts)
          result)
        ;; The ledger counts helper calls too; phase metrics hold only the agents'.
        (let [result (cond-> (execute-workflow-pipeline run-pipeline workflow workflow-input context artifact-store event-stream)
                       usage-ledger (assoc :execution/llm-usage (llm/usage-totals usage-ledger)))]
          (lifecycle/publish-completion-event event-stream workflow-id result)
          (reset! completed? true)
          (display/print-result result opts)
          result))
      (catch Object thrown
        (let [e (:throwable &throw-context)]
          (when-not @completed?
            (lifecycle/publish-failure-event! event-stream workflow-id :interrupted
                                              (messages/t :workflow-runner/stopped {:error (ex-message e)})
                                              (thrown-failure-class thrown e))
            (reset! completed? true))
          (throw+)))
      (finally
        (when-not @completed?
          ;; No failure class: N3 §3.21 says consumers that count failures
          ;; must not count a cancellation.
          (lifecycle/publish-failure-event! event-stream workflow-id :cancelled
                                            (messages/t :workflow-runner/cancelled) nil))
        ;; Every exit path — completion, sandbox-setup failure, throw —
        ;; must release the transit store the caller opened before
        ;; sandbox setup; per-branch closes leaked it on the failure paths.
        (close-artifact-store artifact-store)
        (when sandbox-cleanup
          (sandbox-cleanup)
          (when-not (:quiet opts)
            (println (display/colorize :yellow (messages/t :workflow-runner/sandbox-released)))))))))
