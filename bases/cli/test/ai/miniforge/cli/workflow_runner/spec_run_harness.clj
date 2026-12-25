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
(ns ai.miniforge.cli.workflow-runner.spec-run-harness
  "Runs `run-workflow-from-spec!` once with each collaborator that reaches
   outside the process stubbed, for tests of what one spec-driven run does.

   Layer 0: stubs
   Layer 1: run-spec!"
  (:require
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.automation-edge-correlator.interface :as correlator]
   [ai.miniforge.cli.workflow-runner :as sut]
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.cli.workflow-runner.control :as control]
   [ai.miniforge.cli.workflow-runner.dashboard :as dashboard]
   [ai.miniforge.cli.workflow-runner.display :as display]
   [ai.miniforge.cli.workflow-runner.execution :as execution]
   [ai.miniforge.cli.workflow-runner.execution-mode :as execution-mode]
   [ai.miniforge.cli.workflow-runner.gc-hooks :as gc-hooks]
   [ai.miniforge.cli.workflow-runner.paths :as paths]
   [ai.miniforge.cli.workflow-runner.preflight :as preflight]
   [ai.miniforge.cli.workflow-runner.provenance :as provenance]
   [ai.miniforge.cli.workflow-runner.sandbox :as sandbox]
   [ai.miniforge.cli.workflow-runner.setup :as setup]
   [ai.miniforge.cli.workflow-runner.spec-kanban :as spec-kanban]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.supervisory-state.interface :as supervisory]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} stubs
  "Var → stub for the collaborators of `run-workflow-from-spec!`, with the
   real `create-workflow-context`. RUN-PIPELINE runs as the workflow's
   pipeline, STREAM is the run's event stream, META-CTX the meta-loop
   context `control/meta-loop-context!` returns, and REGISTERED an atom
   that receives the id the run registers with the operator channel. The
   background meta-loop cycle is stubbed out."
  [{:keys [run-pipeline stream meta-ctx registered]}]
  {#'gc-hooks/run-gc-pass-best-effort! (fn [_repo-fn _gc-fn] nil)
   #'gc-hooks/enqueue-workflow-gc-best-effort! (fn [_enqueue-fn _wid] nil)
   #'execution-mode/allowed-mode! (constantly :local)
   #'setup/resolve-workflow-interface (fn [] {:load-workflow (fn [& _] {})
                                              :run-pipeline run-pipeline})
   #'setup/load-or-create-workflow (fn [_load _type _version] {:workflow/id :quick-fix})
   #'context/create-llm-client (constantly :llm-client)
   #'context/decorate-spec-with-runtime-context (fn [spec _opts] spec)
   #'context/spec->workflow-input (constantly {})
   #'sandbox/infer-repo-url (constantly nil)
   #'sandbox/infer-branch (constantly nil)
   #'execution/create-artifact-store (constantly nil)
   #'es/create-event-stream (fn [& _] stream)
   #'supervisory/attach! (constantly nil)
   #'correlator/attach! (constantly nil)
   #'display/start-progress! (constantly (fn [] nil))
   #'control/register-workflow-control! (fn [workflow-id _control-state _stream]
                                          (reset! registered workflow-id))
   #'control/meta-loop-context! (constantly meta-ctx)
   #'control/release-workflow-control! (constantly nil)
   #'dashboard/print-dashboard-status! (constantly nil)
   #'paths/assert-valid-source-root! (constantly nil)
   #'paths/assert-execution-worktree! (constantly nil)
   #'paths/assert-source-dir-alignment! (constantly nil)
   #'provenance/print-runtime-provenance! (constantly nil)
   #'preflight/run-backend-preflight! (constantly nil)
   #'spec-kanban/start-spec! (fn [input _provenance] [nil input])
   #'spec-kanban/finish-spec! (constantly nil)
   #'sut/trigger-meta-loop-after-workflow! (constantly nil)})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-spec!
  "Run `run-workflow-from-spec!` once under `stubs`, with OVERRIDES merged
   over them. RUN-PIPELINE is (fn [workflow input opts]) and returns the
   pipeline's result. SPEC and OPTS are what the run is called with: by
   default a quick-fix spec titled \"t\" and {:quiet true}. Returns
   {:registered <the run's registered id> :stream <its event stream>
   :meta-ctx <the context `control/meta-loop-context!` returned> :result
   <what it returned> :thrown <what it threw, if it threw>}."
  ([run-pipeline overrides]
   (run-spec! run-pipeline overrides {}))
  ([run-pipeline overrides {:keys [spec opts]
                            :or {spec {:spec/title "t" :spec/workflow-type :quick-fix}
                                 opts {:quiet true}}}]
   (let [registered (atom nil)
         stream (es/create-event-stream {:sinks []})
         meta-ctx (agent/create-meta-loop-context (es/create-event-stream {:sinks []}))
         outcome (atom nil)]
     (with-redefs-fn
       (merge (stubs {:run-pipeline run-pipeline :stream stream
                      :meta-ctx meta-ctx :registered registered})
              overrides)
       (fn []
         (with-out-str
           (reset! outcome
                   (try
                     {:result (sut/run-workflow-from-spec! spec opts)}
                     (catch Throwable t {:thrown t}))))))
     (merge {:registered @registered :stream stream :meta-ctx meta-ctx} @outcome))))

(comment ::spec-run-harness)
