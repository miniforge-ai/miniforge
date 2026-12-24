;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.governed-host-reads
  "The phases and gates a governed run may run. A governed run's agent CLI
   edits only the capsule's checkout (N11 §6.1), and nothing copies it
   back to the host worktree, which stays at the base. A phase or gate
   that reads the host worktree would judge, test or ship content the
   agent did not write, or hand the agent host files the capsule keeps
   from it. So a governed run allows only the phases and gates traced as
   reading nothing from the host worktree, and refuses every other one,
   unknown and later ones included, before it runs."
  (:require [ai.miniforge.llm.interface :as llm]
            [ai.miniforge.workflow.messages :as messages]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} capsule-safe-phases
  "The phases a governed run may run, each traced as reading nothing from
   the host worktree:
   :explore — loads :files-in-scope from the capsule's checkout, confined to it (`capsule-checkout/load-files-in-scope`), and searches the knowledge store; no agent, no gates.
   :plan — the planner runs in the capsule; its task holds the context's explore result, the knowledge store, and the operator's packs and Codex pin.
   :implement — loads :files-in-scope from the capsule's checkout, confined to it (`capsule-checkout/load-files-in-scope`), and builds no context pack of the host worktree (`implement-context/resolve-pack-context`); the implementer runs in the capsule with no host session checkpoint; the curator collects its files through the executor only (`curator.evidence/capsule-collection?`); its task holds the knowledge store, and the operator's packs and Codex pin, as :plan's does.
   :verify — runs the test command in the capsule's checkout (`verify/run-tests-in-capsule!`).
   :review — the reviewer runs in the capsule; its task holds implement's files read there (`capsule-checkout/rehydrate-files`), the diff `git-change/run` reads there, the knowledge store, and the operator's packs and Codex pin.
   :done — sets the run's status and reads nothing."
  #{:explore :plan :implement :verify :review :done})

(def ^{:stratum 0} capsule-safe-gates
  "The gates a governed run's phase may carry, each traced as checking the
   phase's artifact, reading the capsule's checkout through the executor, or
   reading only the operator's files on the host:
   :plan-complete — the plan artifact's tasks.
   :codex-consultation — the artifact's :codex/consultation marker.
   :syntax — the artifact's files, and the changed files `git-change/run` reads in the capsule.
   :lint — the repository's linters, run in the capsule (`lint.command`) over files git lists there.
   :no-secrets — the artifact, and git objects `git-change/run` reads in the capsule, diffed in host temp files.
   :format — the artifact's paths, matched against the built-in and operator LSP tools, none from the host worktree's `.miniforge/tools` (`format.tools/project-dir`); a governed repair formats nothing and starts no LSP.
   :policy-verify, :policy-review — implement's files read in the capsule (`policy-pack.worktree`), and its diff read there; the rule checks run on that content.
   :tests-pass, :test — the gated phase's test counts, else the artifact's.
   :coverage — the artifact's coverage figure.
   :review-approved — the review verdict.
   :quality-check — the artifact's quality issues.
   :release-ready — the release output's readiness.
   :policy-pack — the artifact, against the context's packs.
   :stale-references — git in the capsule's checkout (`git-change/run`), and the changed files there, confined to it (`git-change/capsule-file-text`).
   :noop — checks nothing."
  #{:plan-complete :codex-consultation :syntax :lint :no-secrets :format :policy-verify :policy-review
    :tests-pass :test :coverage :review-approved :quality-check :release-ready :policy-pack
    :stale-references :noop})

(defn ^{:stratum 0} governed?
  "True when `ctx` shows any sign of a governed run: mode :governed, an LLM
   client that runs in a capsule or is marked governed
   (`llm/client-governed?`), or the executor's `execute!`
   (`:execution/execute-fn`). A local run shows none of them."
  [ctx]
  (boolean (or (= :governed (get ctx :execution/mode))
               (llm/client-governed? (get ctx :llm-backend))
               (get ctx :execution/execute-fn))))

(defn ^{:stratum 0} capsule-wired?
  "True when `ctx` has all of a governed run's capsule wiring, as the
   runner builds it: mode :governed, the executor, the environment, the
   executor's `execute!`, and a governed client or none. The allowed phases
   and gates reach the capsule only through all of it: the artifact
   session needs the mode, executor and environment, and the gates' git
   and linters need `execute!`."
  [ctx]
  (boolean (and (= :governed (get ctx :execution/mode))
                (get ctx :execution/executor)
                (get ctx :execution/environment-id)
                (get ctx :execution/execute-fn)
                (let [client (get ctx :llm-backend)]
                  (or (nil? client) (llm/client-governed? client))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} refusal
  "The refusal of `interceptor`'s phase in `ctx`, as {:phase :gates
   :message}, or nil. A governed run's phase is refused unless the context
   is `capsule-wired?` and the phase is a `capsule-safe-phases` one whose
   configured gates (the ones `execution-transition/apply-gate-validation`
   runs) are all `capsule-safe-gates` ones; `:gates` names the others. nil
   for a local run."
  [interceptor ctx]
  (when (governed? ctx)
    (let [phase (get-in interceptor [:config :phase] (:name interceptor))
          gates (filterv (complement capsule-safe-gates) (get-in interceptor [:config :gates] []))
          label (str (some-> phase name))]
      (cond
        (not (capsule-wired? ctx))
        {:phase phase :gates gates
         :message (messages/t :governed/capsule-wiring-incomplete {:phase label})}

        (not (contains? capsule-safe-phases phase))
        {:phase phase :gates gates
         :message (messages/t :governed/host-read-phase-refused {:phase label})}

        (seq gates)
        {:phase phase :gates gates
         :message (messages/t :governed/host-read-gates-refused
                              {:phase label :gates (str/join ", " (map name gates))})}))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (refusal {:config {:phase :release}} {:execution/mode :governed})
  :leave-this-here)
