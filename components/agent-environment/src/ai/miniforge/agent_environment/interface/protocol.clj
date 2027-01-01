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
(ns ai.miniforge.agent-environment.interface.protocol
  "What a provider supplies: compute behind a namespace the contract names.
   Providers never decide tenancy, leases or authority; the controller has
   already admitted every call that reaches them. Every operation returns
   data; a provider converts its client's exceptions at its own boundary.")

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} EnvironmentProvider
  (capabilities [provider]
    "The provider's declared `Capabilities`.")
  (probe [provider request]
    "Live preflight: a vector of failure reasons, empty when the provider
     can satisfy `request` now.")
  (provision! [provider target request]
    "Create the environment named by `target` (`:target/namespace`,
     `:target/generation`), recording the generation on what it creates.
     Returns `{:provision/uid s :provision/steps [Step]}`. Optional
     `:provision/workload-uid` identifies the workload returned by creation,
     never one inferred from later observations by name. A failed step
     leaves earlier steps applied and later ones unattempted. If a step is
     uncertain, :provision/reconcile? true retains the reservation for
     authorized recovery without immediate observation or cleanup.")
  (observe [provider target]
    "`{:observed/uid s-or-nil :observed/generation n-or-nil :observed/ready?
     bool}` for `target`; the generation is the one recorded at provision.
     For hosted calls the ledger supplies :target/placement-id and
     :target/workload-uid, the workload identity returned by provision.")
  (exec! [provider target command]
    "Run `{:exec/argv [s] :exec/timeout-ms n}`. Returns `{:exec/exit n
     :exec/stdout s :exec/stderr s}`. Refuses a target whose UID differs. A
     failure after the command may have started, whose end the provider did
     not see, such as its client timing out, carries `:call/may-still-run?
     true` in its anomaly data.")
  (write-file! [provider target path text]
    "Write UTF-8 `text` at `path` inside the environment; a failure whose
     end was unseen is marked as for `exec!`.")
  (read-file [provider target path]
    "The UTF-8 text at `path` inside the environment, or an anomaly; a
     failure whose end was unseen is marked as for `exec!`.")
  (cancel! [provider target]
    "Stop running work; returns `{:cancel/steps [Step]}`.")
  (deprovision! [provider target]
    "Delete everything `provision!` created. Returns `{:deprovision/steps
     [Step]}`; a delete accepted but not confirmed gone is
     `:outcome/uncertain`, never applied."))

(def ^{:stratum 0} not-submitted
  "Explicit synchronous refusal before any submission. Never use for an
   attempted create, a missing reply, or an indeterminate transport."
  {:provision/submission :not-submitted :provision/uid nil
   :provision/steps [{:step/name :step/namespace :step/outcome :outcome/failed}]})

(defprotocol ^{:stratum 0} RecoveryBinding
  "Optional immutable identity of a provider installation. Return a lowercase
   64-digit digest of the independently approved provider identity, or
   :recovery/unbound for legacy installations. This grants no authority."
  (recovery-binding [provider]))

(defprotocol ^{:stratum 0} StagedProvision
  "Optional handoff for callers holding a submission fence."
  (start-provision! [provider target request]
    "Submit all creates synchronously. Return a delay that observes readiness
     and produces the same report as provision! without further creation.
     Only when no create was sent, a provider may return an already
     realized delay with the exact not-submitted report."))

(defprotocol ^{:stratum 0} WorkloadInput
  "Optional delivery to a single workload under one deadline."
  (exec-on-workload! [provider target command until]
    "Withhold stdin until the open channel and original workload UID
     are confirmed. Bound all setup and execution by the earlier of
     until and the command timeout. Refuse input exceeding the
     provider limit. No fallback to ordinary exec."))

(defprotocol ^{:stratum 0} ModelObservationProvider
  "Read-only hosted model readiness with one overall timeout."
  (observe-model-target [provider target timeout-ms]
    "Return the same UID, generation and readiness fields as observe.
     Finish within timeout-ms or return an observe-timeout anomaly."))

(defprotocol ^{:stratum 0} ReadinessProvider
  "What a provider supplies for the readiness judge, beside
   `EnvironmentProvider`; the shapes are `agent-environment-readiness`'s.
   Both refuse a target whose UID differs, as `exec!` does."
  (observe-state [provider target timeout-ms]
    "One read of the environment's workloads, Services, Jobs and admission
     refusals, as an `ObservedState` naming the target's environment UID
     and namespace; or an anomaly. The read must end within `timeout-ms`:
     past it, stop collecting and return an `observe-timeout` anomaly. A
     read changes nothing in the environment, so that anomaly is never
     marked as one whose end was unseen. An interrupt is never thrown: the
     read returns an `observe-interrupted` anomaly, with the thread's
     interrupt flag set again for its caller.")
  (run-check! [provider target check timeout-ms]
    "Run one declared `check` against the environment, stopping it after
     `timeout-ms`. Returns its check result, named by the check's name: the
     status, the connection, the exit code, or `:result/timed-out?` once the
     provider stopped it at the timeout; `:result/escaped?`, never timed out,
     when a process the check started outlived it. An anomaly when it could not run
     the check; one whose end was unseen is marked as for `exec!`. An
     interrupt is never thrown: the call returns a `check-interrupted`
     anomaly marked that way, with the thread's interrupt flag set again."))

(defprotocol ^{:stratum 0} NamespaceKeyProvider
  "Required when offering namespace keys. Issuance happens during provision."
  (revoke-key! [provider target]
    "Withdraw the key binding for this target only. A repeated call on the
     same UID is safe. Return :outcome/applied once access is withdrawn,
     otherwise :outcome/uncertain or an anomaly. Never return credentials."))
