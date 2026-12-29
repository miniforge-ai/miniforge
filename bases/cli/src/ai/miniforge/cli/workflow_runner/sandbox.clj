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
(ns ai.miniforge.cli.workflow-runner.sandbox
  "Container sandbox setup for isolated workflow execution. Runtime-agnostic:
   the host's container runtime is auto-selected (Podman first, Docker
   second), with MINIFORGE_RUNTIME as the explicit override.

   The repo/branch the container checks out is resolved by
   `ai.miniforge.cli.workflow-runner.sandbox-clone-target`.

   Stratification (intra-namespace):
   Layer 0 — `sandbox-release-fn`, the `infer-branch` / `infer-repo-url`
             re-exports, `prepare-sandbox` (no in-ns deps).
   Layer 1 — `setup-sandbox-context` (composes Layer 0)."
  (:require
   [ai.miniforge.cli.runtime-env :as runtime-env]
   [ai.miniforge.cli.workflow-runner.display :as display]
   [ai.miniforge.cli.workflow-runner.sandbox-clone-target :as clone-target]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.workflow.interface :as workflow]))

;------------------------------------------------------------------------------ Layer 0

;; No in-namespace dependencies.
(defn ^{:stratum 0} sandbox-release-fn [executor environment-id]
  (fn []
    (try
      (dag/release-environment! executor environment-id)
      (catch Exception _ nil))))

;; Relocated public vars re-exported so existing `:require [...
;; workflow-runner.sandbox :as sandbox]` call sites resolve unchanged —
;; same convention as the workflow-runner split (miniforge#1667).
(def ^{:stratum 0} infer-branch clone-target/infer-branch)

(def ^{:stratum 0} infer-repo-url clone-target/infer-repo-url)

;; Sandbox preparation — expressed in the clone-target vocabulary.
;; The repo goes to acquire-environment! so the executor's bootstrap clones
;; it with a credential and records the remote that persist/restore and
;; release authenticate against; a separate clone after acquisition left
;; both without one. A branch the remote lacks now fails acquisition rather
;; than silently leaving the default branch checked out. The run was refused
;; before this when the spec has no repository to clone.
;; RUN-LIMIT, a governed run's :run-time-limit, makes the capsule stop
;; itself by the run's deadline (N11 §2.2): the executor gives it the time
;; left as it launches, and with none left the run's timeout is thrown. nil
;; leaves it running until release. The deadline is read first, so no
;; runtime is probed after it. With one, the image is not built here: the
;; OCI executor builds a missing image as it acquires the capsule, under
;; the same deadline.
(defn ^{:stratum 0} prepare-sandbox [spec enriched-spec run-limit]
  (let [deadline    (workflow/capsule-deadline-ms run-limit)
        prep-result (dag/prepare-runtime-executor!
                     (cond-> (runtime-env/selection-config {:image-type :clojure})
                       deadline (assoc :ensure-image? false :deadline-ms deadline)))]
    (if-not (dag/ok? prep-result)
      prep-result
      (let [executor   (:executor (dag/unwrap prep-result))
            env-config (cond-> {:repo-url (clone-target/infer-repo-url spec enriched-spec)
                                :branch (clone-target/infer-branch spec enriched-spec)}
                         deadline (assoc :deadline-ms deadline))
            env-result (dag/acquire-environment! executor (random-uuid) env-config)]
        (if-not (dag/ok? env-result)
          env-result
          (dag/ok {:executor executor
                   :environment-id (:environment-id (dag/unwrap env-result))
                   ;; The capsule's own record, :egress/open? included, for
                   ;; the run's governed egress warning (N11-delta-2 EG.41).
                   :environment-metadata (:metadata (dag/unwrap env-result))
                   :sandbox-workdir "/workspace"}))))))

;------------------------------------------------------------------------------ Layer 1

;; Composes Layer 0. A sandbox that fails or returns after the run's
;; deadline gives the run's timeout as :execution/timed-out-before-start,
;; so the run fails with its timeout and starts no phase, as a governed run
;; whose own acquisition times out does. A capsule returned by then is
;; still in the context, for the run's evidence, and released with the
;; cleanup. Any other failure is a :sandbox-error.
(defn ^{:stratum 1} setup-sandbox-context [base-context sandbox? spec enriched-spec quiet]
  (if-not sandbox?
    [base-context nil]
    (do
      (when-not quiet
        (println (display/colorize :yellow "🐳 Setting up sandbox container...")))
      (let [run-limit        (get base-context :run-time-limit)
            [result thrown]  (workflow/call-before-deadline
                              run-limit #(prepare-sandbox spec enriched-spec run-limit))
            timeout          (or (when (and result (not (dag/ok? result)))
                                   (workflow/acquisition-timeout run-limit result))
                                 thrown)
            {:keys [executor environment-id] :as acquired} (when (dag/ok? result) (dag/unwrap result))
            context          (cond-> base-context
                               acquired (merge (select-keys acquired [:executor :environment-id
                                                                      :environment-metadata :sandbox-workdir])))
            release          (when acquired (sandbox-release-fn executor environment-id))]
        (cond
          timeout
          [(assoc context :execution/timed-out-before-start timeout) release]

          (not acquired)
          [(assoc base-context :sandbox-error result) nil]

          :else
          (do
            (when-not quiet
              (println (display/colorize :green "  ✓ Sandbox container ready")))
            [context release]))))))
