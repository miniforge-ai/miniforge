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
(ns ai.miniforge.agent.reviewer.prompts
  "Reviewer prompt assembly.

   Extracted from `ai.miniforge.agent.reviewer` as PR-E of the
   decomposition stack (#1039 scope → #1041 issues → #1042 gates → this).

   Holds the prompt-side concerns:
   - Loading and caching the reviewer's system prompt + prompt-data EDN
     (`reviewer-system-prompt`, `reviewer-prompt-data`).
   - The main-turn progress monitor + max-turns fallback knobs that gate
     stream supervision.
   - The artifact formatter that turns a `CodeArtifact` into the
     markdown the LLM sees (`format-artifact-for-review`).
   - The user-prompt builder, including the scope-bound `## Scope`
     section, the task's acceptance criteria, the plan's tasks that depend on
     it and the warnings implement's gates passed the change with
     (`build-review-prompt`).
   - The bounded enumeration-retry prompt used when the LLM rejects
     without enumerating blockers (`enumeration-retry-prompt`), and the
     evidence-retry prompt used when the evidence a spec-level approval
     cites does not hold (`evidence-retry-prompt`).

   Prompt content stays in English on purpose — these are LLM instructions,
   not operator-facing copy, and the LLM was trained on English templates.
   Localization rule 050 applies to UI/log text, not LLM prompts. The
   system prompt lives in `resources/prompts/reviewer.edn`; this namespace
   only orchestrates loading + per-call template substitution."
  (:require [ai.miniforge.agent.acceptance-criteria :as criteria]
            [ai.miniforge.agent.context-budget :as context-budget]
            [ai.miniforge.agent.gate-findings :as gate-findings]
            [ai.miniforge.agent.messages :as msg]
            [ai.miniforge.agent.prompts :as prompts]
            [ai.miniforge.agent.reviewer.evidence-gate :as evidence-gate]
            [ai.miniforge.agent.reviewer.scope :as scope]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; Prompt resource loading
(def ^{:stratum 0} reviewer-system-prompt
  "System prompt for the reviewer agent."
  (delay (prompts/load-prompt :reviewer)))

(def ^{:stratum 0} reviewer-prompt-data
  "Full prompt data map for the reviewer agent.
   Exposes knobs like :prompt/progress-monitor that gate stream supervision."
  (delay (prompts/load-prompt-data :reviewer)))

(def ^{:stratum 0} default-reviewer-max-turns
  "Fallback when reviewer.edn omits :prompt/max-turns. Authority is
   the EDN; this constant only protects against malformed prompt
   resources."
  20)

(def ^{:stratum 0} default-enumeration-retry-max-turns
  "Fallback when reviewer.edn omits :prompt/enumeration-retry-max-turns.
   Authority is the EDN; this constant only protects against malformed
   prompt resources."
  6)

;; Artifact rendering
(defn ^{:stratum 0} format-artifact-for-review
  "Format a code artifact into a readable string for the LLM prompt."
  [artifact]
  (cond
    ;; CodeArtifact with :code/files
    (seq (:code/files artifact))
    (str/join "\n\n"
              (map (fn [{:keys [path content action]}]
                     (str "### " path " (" (name (or action :unknown)) ")\n"
                          "```\n" content "\n```"))
                   (:code/files artifact)))

    ;; A CodeArtifact that changed no files, usually because the
    ;; implementer reports the work already done: the review checks the
    ;; task against the repository instead.
    (and (map? artifact) (contains? artifact :code/files))
    (msg/t :reviewer.prompt/no-changed-files
           {:summary (or (not-empty (str (:code/summary artifact)))
                         (msg/t :reviewer.prompt/no-summary))})

    ;; Plain string
    (string? artifact)
    artifact

    ;; Fallback
    :else
    (pr-str artifact)))

(defn- ^{:stratum 0} format-test-results
  "Test results as prompt text. A string is shown as given. A map is printed
   without `[:metrics :test-output]`, the test runner's raw output: the prompt
   would carry it verbatim, and a whole-suite run's output outgrows the
   reviewer's context window."
  [tests]
  (if (string? tests)
    tests
    (pr-str (cond-> tests
              (map? (get tests :metrics)) (update :metrics dissoc :test-output)))))

(defn- ^{:stratum 0} dependent-task-entry [dependent]
  (let [description (criteria/bullet-text (str (:task/description dependent)))
        criterion-lines (map criteria/bullet-text (criteria/items (:task/acceptance-criteria dependent)))
        files (:task/exclusive-files dependent)]
    (cond-> {"description" description
             "criteria" criterion-lines}
      (seq files) (assoc "files" (str/join ", " files)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} reviewer-window
  "The reviewer's context-window reserve and inline cap from reviewer.edn,
   checked against `context-budget/WindowConfig` when this namespace loads."
  (context-budget/window-config @reviewer-prompt-data))

(defn ^{:stratum 1} create-reviewer-progress-monitor
  "Reviewer main-turn progress monitor. Thresholds live in
   resources/prompts/reviewer.edn (:prompt/progress-monitor). Falls
   back to the framework default when the EDN omits the block."
  []
  (prompts/load-progress-monitor @reviewer-prompt-data
                                 :prompt/progress-monitor))

(defn ^{:stratum 1} format-artifact-manifest
  "Compact manifest of the artifact-under-review for the shed path (N12 §5):
   each file's path, action, and size — not its inlined body. The reviewer
   runs read-only with native Read/Grep disallowed, so it fetches any file
   on demand via `context_read`, which reads through to the worktree on a
   cache miss. Lists through `context-budget/format-manifest`, as the
   planner's shed path does; a file without an action shows `unknown`.

   Only `:code/files` artifacts carry sheddable bodies; plain-string / other
   shapes have nothing to shed and fall back to the full rendering (the
   budget ladder treats those as a zero sheddable-unit count, so this
   fallback is never reached on the shed branch — it just keeps the
   formatter total over every artifact shape)."
  [artifact]
  (if (seq (:code/files artifact))
    (context-budget/format-manifest
     (map #(update % :action (fnil identity :unknown)) (:code/files artifact)))
    (format-artifact-for-review artifact)))

;; User-prompt assembly
(defn ^{:stratum 1} build-review-prompt
  "Construct the user prompt for LLM review from task data.

   `artifact-fmt` selects how the artifact-under-review is rendered: full
   bodies by default (`format-artifact-for-review`), or a compact manifest
   (`format-artifact-manifest`) on the N12 §5 shed path when the full prompt
   would overflow the model's context window."
  ([input] (build-review-prompt input format-artifact-for-review))
  ([input artifact-fmt]
   (let [artifact (or (:task/artifact input) input)
         description (or (:task/description input) "")
         title (or (:task/title input) "")
         intent (or (:task/intent input) "")
         constraints (or (:task/constraints input) "")
         acceptance-criteria (criteria/items (:task/acceptance-criteria input))
         tests (:task/tests input)
         codex-landings (:task/codex-landings input)
         gate-warnings (:task/gate-warnings input)
         dependent-tasks (:task/dependent-tasks input)
         base-diff (:task/base-diff input)
         review-scope (scope/effective-review-scope input)
         artifact-text (artifact-fmt artifact)]
     (prompts/render-template
      (get @reviewer-prompt-data :prompt/user-template)
      {"title" title
       "has_title" (not (str/blank? title))
       "description" description
       "has_description" (not (str/blank? description))
       "intent" (if (string? intent) intent (pr-str intent))
       "has_intent" (not (str/blank? (str intent)))
       "review_scope" review-scope
       "constraints" (if (string? constraints) constraints (pr-str constraints))
       "has_constraints" (not (str/blank? (str constraints)))
       "has_acceptance_criteria" (some? acceptance-criteria)
       "acceptance_criteria" (map criteria/bullet-text acceptance-criteria)
       "cite_evidence" (evidence-gate/asks-evidence? input artifact)
       "has_dependent_tasks" (boolean (seq dependent-tasks))
       "dependent_tasks" (map dependent-task-entry dependent-tasks)
       "artifact_text" artifact-text
       "has_tests" (some? tests)
       "tests" (when (some? tests) (format-test-results tests))
       "has_codex" (not (str/blank? (str codex-landings)))
       "codex_landings" (str codex-landings)
       "has_gate_warnings" (boolean (seq gate-warnings))
       "gate_warnings" (gate-findings/results->text gate-warnings)
       "has_base_diff" (not (str/blank? base-diff))
       "base_diff" (str base-diff)}))))

;; Retries
(defn- ^{:stratum 1} retry-prompt [user-prompt template-key substitutions]
  (str user-prompt
       "\n\n---\n\n"
       (prompts/render-template
        (get @reviewer-prompt-data template-key)
        substitutions)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} enumeration-retry-prompt
  "Build the enumeration-retry prompt: the ORIGINAL review user-prompt (so the
   retry has the same artifact/diff evidence the first call had — `llm/chat`
   is single-turn with no history) followed by the retry instruction with the
   prior malformed output for reference."
  [user-prompt prior-content]
  (retry-prompt user-prompt :prompt/enumeration-retry-template
                {:prior-content prior-content}))

(defn ^{:stratum 2} evidence-retry-prompt
  "Build the evidence-retry prompt: the ORIGINAL review user-prompt, then the
   retry instruction with FINDINGS, the evidence gate's reasons the approval
   does not stand, and the prior output for reference."
  [user-prompt prior-content findings]
  (retry-prompt user-prompt :prompt/evidence-retry-template
                {:prior-content prior-content :findings findings}))
