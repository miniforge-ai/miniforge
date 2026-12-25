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
(ns ai.miniforge.agent.implementer.prompt
  "Implementer prompt text: the system prompt and its prompt data, the
   task text with its files, acceptance criteria, plan, intent, review,
   verify, gate-failure, gate-warning, prior-attempt and phase-handoff
   sections, the user prompt, and the submission-retry prompt."
  (:require
   [ai.miniforge.agent.context-budget :as context-budget]
   [ai.miniforge.agent.gate-findings :as gate-findings]
   [ai.miniforge.agent.implementer.handoff :as impl-handoff]
   [ai.miniforge.agent.prompts :as prompts]
   [ai.miniforge.repo-index.interface :as messages]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} implementer-system-prompt
  "System prompt for the implementer agent.
   Loaded from EDN resource for configurability."
  (delay (prompts/load-prompt :implementer)))

(def ^{:stratum 0} implementer-prompt-data
  "Full prompt data map for the implementer agent."
  (delay (prompts/load-prompt-data :implementer)))

;; Prompt formatting
(defn ^{:stratum 0} format-repo-map
  "Format a repo map for inclusion in the user prompt."
  [repo-map-text]
  (when (and repo-map-text (not (str/blank? repo-map-text)))
    (str "\n\n## " (messages/t :prompt/repo-map-section-title) "\n\n"
         (messages/t :prompt/repo-map-header)
         "\n\n" repo-map-text)))

(defn- ^{:stratum 0} format-file-block
  "Format a single file as a markdown code block."
  [{:keys [path content truncated?]}]
  (str "\n### " path
       (when truncated? " (truncated)")
       "\n```\n" content "\n```"))

;; Task → text conversion
(defn- ^{:stratum 0} format-plan-section
  "Format the plan as a markdown section."
  [plan]
  (str "\n\n## " (messages/t :prompt/plan-header) "\n\n"
       (if (string? plan) plan (pr-str plan))))

(defn- ^{:stratum 0} format-intent-section
  "Format the intent as a markdown section."
  [intent]
  (str "\n\n## " (messages/t :prompt/intent-header) "\n\n"
       (pr-str intent)))

(defn- ^{:stratum 0} format-review-section
  "Format review feedback as a markdown section."
  [review-feedback]
  (str "\n\n## " (messages/t :prompt/review-feedback-header) "\n\n"
       (messages/t :prompt/review-feedback-intro) "\n\n"
       (if (string? review-feedback) review-feedback (pr-str review-feedback))))

(defn- ^{:stratum 0} format-verify-section
  "Format verify failures as a markdown section."
  [verify-failures]
  (str "\n\n## " (messages/t :prompt/test-failures-header) "\n\n"
       (messages/t :prompt/test-failures-intro) "\n\n"
       (if-let [test-results (:test-results verify-failures)]
         (str (messages/t :prompt/test-results-label) "\n" (pr-str test-results))
         (str (messages/t :prompt/verify-details-label) "\n" (pr-str verify-failures)))
       (when-let [test-output (:test-output verify-failures)]
         (str "\n\n" (messages/t :prompt/test-output-label) "\n" test-output))))

(defn- ^{:stratum 0} format-gate-results-section
  "Format gate results under the header and intro named by the message keys:
   each error of a `{:gate :errors}` denial, or each warning of a
   `{:gate :warnings}` entry. The latest denial reads as instructions: the
   same change resubmitted unchanged is denied again. Earlier rounds'
   denials read as constraints the next change must keep; warnings, as
   items to check."
  [header-key intro-key gate-results]
  (str "\n\n## " (messages/t header-key) "\n\n"
       (messages/t intro-key) "\n\n"
       (gate-findings/results->text gate-results)
       "\n"))

(defn- ^{:stratum 0} format-prior-attempts-section
  "Format prior attempt context as a prominent warning section."
  [{:keys [attempt-number prior-error instruction]}]
  (str "\n\n## ⚠️ RETRY — Attempt " attempt-number "\n\n"
       "**Previous attempt failed:** " prior-error "\n\n"
       "**" instruction "**\n"))

(defn ^{:stratum 0} task-sections
  "The evidence sections `task->text` will actually render for `task`,
   in render order — the ONE place the render predicates live, so the
   prompt-section telemetry can only ever claim what was rendered.
   The gate-failure sections render on non-empty; the others on presence."
  [task]
  (when (map? task)
    (cond-> []
      (:task/prior-attempts task) (conj :task/prior-attempts)
      (seq (:task/gate-failures task)) (conj :task/gate-failures)
      (seq (:task/earlier-gate-failures task)) (conj :task/earlier-gate-failures)
      (seq (:task/gate-warnings task)) (conj :task/gate-warnings)
      (:task/phase-handoff task) (conj :task/phase-handoff)
      (:task/review-feedback task) (conj :task/review-feedback)
      (:task/verify-failures task) (conj :task/verify-failures))))

(defn- ^{:stratum 0} format-phase-handoff-section
  "Format a structured phase handoff as a prominent repair section."
  [phase-handoff]
  (str "\n\n## " (messages/t :prompt/phase-handoff-header) "\n\n"
       (messages/t :prompt/phase-handoff-intro) "\n\n"
       (impl-handoff/format-phase-handoff-findings (impl-handoff/phase-handoff-findings phase-handoff))))

(defn- ^{:stratum 0} format-list-section
  "A markdown section with the catalog's HEADER-KEY text as its heading,
   its INTRO-KEY text, and one bullet per item of ITEMS, each rendered by
   ITEM-TEXT."
  [header-key intro-key item-text items]
  (str "\n\n## " (messages/t header-key) "\n\n"
       (messages/t intro-key) "\n\n"
       (str/join "\n" (map #(str "- " (item-text %)) items))))

(defn- ^{:stratum 0} criterion-text
  "CRITERION with its later lines, after LF, CRLF or a bare CR, indented
   under its bullet, so a multi-line criterion stays one bullet."
  [criterion]
  (str/replace criterion #"\r\n|\r|\n" "\n  "))

(defn- ^{:stratum 0} path-text
  "PATH as an EDN string literal. `pr-str` escapes its quotes and
   backslashes, so no two paths render alike, and its LF and CR characters,
   the only Markdown line endings, so the path stays on its bullet's line.
   A character it does not escape, such as a Unicode line separator,
   prints as it is, inside the quotes."
  [path]
  (pr-str path))

(defn- ^{:stratum 0} task-paths
  "A task's paths as review scopes to them (`reviewer.scope/
   effective-review-scope`): non-string and blank entries dropped, each
   trimmed, each once. Nil when none remain or PATHS is not a collection."
  [paths]
  (when (coll? paths)
    (->> paths
         (keep #(when (string? %) (not-empty (str/trim %))))
         distinct
         seq)))

(defn- ^{:stratum 0} criteria-items
  "A task's acceptance criteria as trimmed, non-blank strings, in order. A
   plan written by hand may give one criterion as a lone string; it is one
   item. Non-string and blank entries are dropped. Trimming keeps a leading
   or trailing newline from rendering an empty bullet or a blank line. Nil
   when none remain or CRITERIA is neither a string nor a collection."
  [criteria]
  (->> (cond (string? criteria) [criteria]
             (coll? criteria) criteria)
       (keep #(when (string? %) (not-empty (str/trim %))))
       seq))

(defn ^{:stratum 0} format-existing-files-manifest
  "The existing-files section with every file listed by path, action and
   size under its heading, the bodies left for `context_read` (N12 §5)."
  [files]
  (when-let [manifest (context-budget/format-manifest files)]
    (str "\n\n## " (messages/t :prompt/existing-files-section-title) "\n\n" manifest)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} format-existing-files
  "Format existing file contents for inclusion in the user prompt."
  [files]
  (when (seq files)
    (str "\n\n## " (messages/t :prompt/existing-files-section-title) "\n\n"
         (messages/t :prompt/existing-files-header) "\n"
         (->> files (map format-file-block) (str/join "\n")))))

(def ^{:stratum 1} implementer-window
  "The implementer's context-window reserve and inline cap from
   implementer.edn, checked against `context-budget/WindowConfig` when this
   namespace loads."
  (context-budget/window-config @implementer-prompt-data))

(defn ^{:stratum 1} build-effective-system-prompt
  "Append behavior addendum to the base system prompt."
  [input]
  (str @implementer-system-prompt
       (get input :task/behavior-addendum "")))

(defn ^{:stratum 1} submission-retry-prompt
  "Submission-only retry prompt: re-feed the task + the prior (prose) output
   and ask the implementer to deliver the actual file writes now."
  [task-text prior-content]
  (prompts/render-template (get @implementer-prompt-data :prompt/submission-retry-template)
                           {:task-text task-text :prior-content prior-content}))

(defn ^{:stratum 1} task->text
  "Convert a task to text for the LLM.
   Includes plan and intent when available for richer context."
  [task]
  (cond
    (string? task) task
    (map? task) (let [desc (or (:task/description task) (:description task) (:content task))
                      files-in-scope (task-paths (:task/files-in-scope task))
                      acceptance-criteria (criteria-items (:task/acceptance-criteria task))
                      plan (:task/plan task)
                      intent (:task/intent task)
                      phase-handoff (:task/phase-handoff task)
                      review-feedback (:task/review-feedback task)
                      verify-failures (:task/verify-failures task)
                      gate-failures (:task/gate-failures task)
                      earlier-gate-failures (:task/earlier-gate-failures task)
                      gate-warnings (:task/gate-warnings task)
                      prior-attempts (:task/prior-attempts task)
                      sections (set (task-sections task))
                      leading (cond-> []
                                (sections :task/prior-attempts)
                                (conj (format-prior-attempts-section prior-attempts))
                                (sections :task/gate-failures)
                                (conj (format-gate-results-section
                                       :prompt/gate-failures-header
                                       :prompt/gate-failures-intro
                                       gate-failures))
                                (sections :task/earlier-gate-failures)
                                (conj (format-gate-results-section
                                       :prompt/earlier-gate-failures-header
                                       :prompt/earlier-gate-failures-intro
                                       earlier-gate-failures))
                                (sections :task/gate-warnings)
                                (conj (format-gate-results-section
                                       :prompt/gate-warnings-header
                                       :prompt/gate-warnings-intro
                                       gate-warnings))
                                (sections :task/phase-handoff)
                                (conj (format-phase-handoff-section phase-handoff))
                                desc
                                (conj desc))
                      task-lists (cond-> []
                                   (seq files-in-scope)
                                   (conj (format-list-section :prompt/task-files-header
                                                              :prompt/task-files-intro
                                                              path-text
                                                              files-in-scope))
                                   (seq acceptance-criteria)
                                   (conj (format-list-section :prompt/acceptance-criteria-header
                                                              :prompt/acceptance-criteria-intro
                                                              criterion-text
                                                              acceptance-criteria)))
                      trailing (cond-> []
                                 plan
                                 (conj (format-plan-section plan))
                                 (and intent (map? intent))
                                 (conj (format-intent-section intent))
                                 (sections :task/review-feedback)
                                 (conj (format-review-section review-feedback))
                                 (sections :task/verify-failures)
                                 (conj (format-verify-section verify-failures)))]
                  ;; Lists alone fall back to pr-str, which carries them too.
                  ;; The existing files are left out: `build-user-prompt`
                  ;; adds them, and a shed prompt must not carry their bodies.
                  (if (or (seq leading) (seq trailing))
                    (str/join "" (concat leading task-lists trailing))
                    (pr-str (dissoc task :task/existing-files))))
    :else (str task)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} format-existing-files-shed
  "The shed path's existing-files section (N12 §5). `:keep-inline?` bodies
   (the codex pin) stay inlined, and the other files are listed by path,
   action and size, their bodies left for `context_read`."
  [files]
  (let [{kept true shed false} (group-by #(boolean (:keep-inline? %)) files)]
    (if (seq kept)
      (str (format-existing-files kept)
           (some->> (context-budget/format-manifest shed) (str "\n\n")))
      (format-existing-files-manifest shed))))

;; LLM invocation helpers
(defn ^{:stratum 2} build-user-prompt
  "Build the user prompt for the implementer, with the existing files'
   bodies inlined, or listed by `format-files` (on the shed path,
   `format-existing-files-shed` or `format-existing-files-manifest`)."
  ([task-text input]
   (build-user-prompt task-text input format-existing-files))
  ([task-text input format-files]
   (str (messages/t :prompt/implement-task-prefix) "\n\n"
        task-text
        (format-repo-map (:task/repo-map input))
        (format-files (:task/existing-files input))
        "\n\n" (messages/t :prompt/output-instruction)
        "\n\n" (messages/t :prompt/already-impl-instruction) "\n"
        (messages/t :prompt/already-impl-template))))
