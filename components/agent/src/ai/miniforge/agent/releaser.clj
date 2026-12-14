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
(ns ai.miniforge.agent.releaser
  "Releaser agent implementation.
   Generates branch names, commit messages, PR titles and descriptions
   for the release phase."
  (:require
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.budget :as budget]
   [ai.miniforge.agent.edn-response :as edn-response]
   [ai.miniforge.agent.model :as model]
   [ai.miniforge.agent.prompts :as prompts]
   [ai.miniforge.agent.result-boundary :as result-boundary]
   [ai.miniforge.agent.role-config :as role-config]
   [ai.miniforge.agent.specialized :as specialized]
   [ai.miniforge.agent.usage :as usage]
   [ai.miniforge.schema.interface :as schema]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.response.interface :as response]
   [clojure.string :as str]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

;; Releaser-specific schemas
(def ^{:stratum 0} ReleaseArtifact
  [:map
   [:release/id uuid?]
   [:release/branch-name [:re #"^[a-zA-Z0-9][a-zA-Z0-9._/\-]{0,99}$"]]
   [:release/commit-message [:string {:min 1}]]
   [:release/pr-title [:string {:min 1 :max 70}]]
   [:release/pr-description [:string {:min 1}]]
   [:release/files-summary {:optional true} [:string {:min 1}]]
   [:release/created-at {:optional true} inst?]])

;; System Prompt - loaded from resources/prompts/releaser.edn
(def ^{:stratum 0} releaser-system-prompt
  "System prompt for the releaser agent.
   Loaded from EDN resource for configurability."
  (delay (prompts/load-prompt :releaser)))

(defn ^{:stratum 0} summarize-files
  "Create a summary of file operations."
  [files]
  (let [by-action (group-by :action files)
        created (count (:create by-action))
        modified (count (:modify by-action))
        deleted (count (:delete by-action))
        parts (cond-> []
                (pos? created) (conj (str created " file" (when (> created 1) "s") " created"))
                (pos? modified) (conj (str modified " file" (when (> modified 1) "s") " modified"))
                (pos? deleted) (conj (str deleted " file" (when (> deleted 1) "s") " deleted")))]
    (if (seq parts)
      (str/join ", " parts)
      "no file changes")))

(defn ^{:stratum 0} parse-release-response
  "Parse the LLM response to extract release artifact.
   Handles both EDN in code blocks and plain EDN.
   Returns nil if the parsed result is not a map."
  [response-content]
  (edn-response/read-response-map any? response-content))

(defn ^{:stratum 0} slugify
  "Convert a string to a URL-safe slug.
   Handles basic ASCII transliteration and normalizes spacing."
  [s]
  (let [input (or s "change")
        ;; Basic ASCII transliteration for common characters
        transliterated (-> input
                           (str/replace #"[àáâãäå]" "a")
                           (str/replace #"[èéêë]" "e")
                           (str/replace #"[ìíîï]" "i")
                           (str/replace #"[òóôõö]" "o")
                           (str/replace #"[ùúûü]" "u")
                           (str/replace #"[ñ]" "n")
                           (str/replace #"[ç]" "c")
                           (str/replace #"[ß]" "ss"))
        slug (-> transliterated
                 str/lower-case
                 (str/replace #"[^a-z0-9\s-]" "")
                 (str/replace #"\s+" "-")
                 (str/replace #"-+" "-")
                 (str/replace #"^-|-$" ""))]
    (subs slug 0 (min 40 (count slug)))))

;; make-fallback-artifact removed — silent fallback masks real failures,
;; prevents retry/repair from working, and short-circuits checkpoint resume.
(defn ^{:stratum 0} repair-release-artifact
  "Attempt to repair a release artifact based on validation errors."
  [artifact errors _context]
  (let [repaired (atom artifact)]
    ;; Fix missing ID
    (when-not (:release/id @repaired)
      (swap! repaired assoc :release/id (random-uuid)))

    ;; Fix branch name with spaces
    (when (str/includes? (:release/branch-name @repaired "") " ")
      (swap! repaired update :release/branch-name
             #(str/replace % " " "-")))

    ;; Truncate PR title if too long
    (when (> (count (:release/pr-title @repaired "")) 70)
      (swap! repaired update :release/pr-title
             #(str (subs % 0 67) "...")))

    ;; Ensure commit message has content
    (when (str/blank? (:release/commit-message @repaired))
      (swap! repaired assoc :release/commit-message "chore: update"))

    ;; Ensure PR description has content
    (when (str/blank? (:release/pr-description @repaired))
      (swap! repaired assoc :release/pr-description "## Summary\nUpdates as described in the commit."))

    {:status :success
     :output @repaired
     :repairs-made (when (not= artifact @repaired)
                     {:original-errors errors})}))

;; Public API
(def ^{:stratum 0} ^:private releaser-disallowed-tools
  "Native tools the releaser must not call. Its hook tool policy
   (config/agent/tool-policy.edn) gives it no shell, and Cursor, which
   runs with --force, is restricted only by deny rules, so Bash becomes
   Cursor's `Shell(*)` deny. Edit and MultiEdit stay off this list:
   Cursor folds them into the `Write(**)` rule the releaser needs for its
   PR drafts, and the hook refuses them under Claude."
  ["Bash"])

(defn ^{:stratum 0} release-summary
  [artifact]
  {:id (:release/id artifact)
   :branch (:release/branch-name artifact)
   :pr-title (:release/pr-title artifact)
   :files-summary (:release/files-summary artifact)})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} invoke-releaser-session
  "Session body for the releaser: build mcp-opts, call LLM.

   `effective-system` is the base releaser prompt with the
   phase-filtered policy addendum appended by the caller (mirrors
   reviewer/implementer wiring so the releaser sees the same compiled
   standards pack)."
  [session llm-client user-prompt effective-system config context on-chunk]
  (let [budget-usd (budget/resolve-cost-budget-usd :releaser config context)
        mcp-opts (assoc (artifact-session/session->mcp-opts session budget-usd 15)
                        :disallowed-tools releaser-disallowed-tools)]
    (or (artifact-session/cursor-allowlist-refusal session llm-client mcp-opts)
        (if on-chunk
          (llm/chat-stream llm-client user-prompt on-chunk
                           (merge {:system effective-system} mcp-opts))
          (llm/chat llm-client user-prompt
                    (merge {:system effective-system} mcp-opts))))))

;; Releaser functions
(defn ^{:stratum 1} validate-release-artifact
  [artifact]
  (let [schema-valid? (m/validate ReleaseArtifact artifact)]
    (if-not schema-valid?
      {:valid? false
       :errors (schema/explain ReleaseArtifact artifact)}
      ;; Additional validations
      (cond
        ;; PR title too long
        (> (count (:release/pr-title artifact "")) 70)
        {:valid? false
         :errors {:pr-title "PR title exceeds 70 characters"}}

        ;; Commit message empty first line
        (str/blank? (first (str/split-lines (:release/commit-message artifact ""))))
        {:valid? false
         :errors {:commit-message "Commit message first line cannot be empty"}}

        :else
        {:valid? true :errors nil}))))

(defn ^{:stratum 1} input->text
  "Convert input to text for the LLM."
  [input context]
  (let [code-artifact (:code-artifact input)
        task-description (:task-description input)
        files (:code/files code-artifact)
        file-summary (when files (summarize-files files))]
    (str "Generate release metadata for the following changes:\n\n"
         (when task-description
           (str "## Task Description\n" task-description "\n\n"))
         (when (:code/summary code-artifact)
           (str "## Implementation Summary\n" (:code/summary code-artifact) "\n\n"))
         (when file-summary
           (str "## Files Changed\n" file-summary "\n\n"))
         (when files
           (str "## File Details\n"
                (str/join "\n" (map #(str "- " (name (:action %)) ": " (:path %)) files))
                "\n\n"))
         (when-let [repo (:repository context)]
           (str "## Repository\n" repo "\n\n")))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create-releaser
  "Create a Releaser agent with optional configuration overrides.

   Options:
   - :config - Agent configuration (model, temperature, etc.)
   - :logger - Logger instance
   - :llm-backend - LLM client (if not provided, uses :llm-backend from context)

   Example:
     (create-releaser)
     (create-releaser {:config {:model \"claude-sonnet-4-6\" :temperature 0.3}})"
  [& [opts]]
  (let [logger (or (:logger opts)
                   (log/create-logger {:min-level :info :output (fn [_])}))
        config (->> (merge (role-config/agent-llm-default :releaser)
                           (:config opts))
                    (model/apply-default-model :releaser)
                    (budget/apply-default-budget :releaser))]
    (specialized/create-base-agent
     {:role :releaser
      :system-prompt @releaser-system-prompt
      :config config
      :logger logger

      :invoke-fn
      (fn [context input]
        (let [llm-client (model/resolve-llm-client-for-role
                          :releaser
                          (get opts :llm-backend (:llm-backend context)))
              on-chunk (:on-chunk context)
              user-prompt (input->text input context)
              effective-system (str @releaser-system-prompt
                                    (get input :task/behavior-addendum ""))]
          (if llm-client
            ;; Use the real LLM with artifact session for MCP tool support
            (let [{:keys [llm-result artifact worktree-artifacts
                          codex-answers codex-answer-log]}
                  (artifact-session/with-session context
                    #(invoke-releaser-session % llm-client user-prompt
                                              effective-system config context on-chunk))
                  llm-response llm-result
                  normalized (result-boundary/normalize-llm-result
                              {:role :release
                               :response llm-response
                               :worktree-artifacts worktree-artifacts
                               :artifact artifact
                               :parse-response parse-release-response})
                  metrics (usage/with-spend {} (usage/total [normalized]))]
              (log/info logger :releaser :releaser/llm-called
                        {:data {:success (llm/success? llm-response)
                                :tokens (:tokens normalized)
                                :streaming? (boolean on-chunk)}})
              ;; §7.7.2 explicit answers: recorded peg answers (and the
              ;; lost-vs-unanswered answer-log marker) ride the releaser
              ;; result on success AND failure so the release phase can
              ;; hand them to the consultation summary.
              (cond->
               (if (result-boundary/usable-content? normalized)
                (let [parsed (result-boundary/authoritative-payload normalized)]
                  (if parsed
                    (let [release-with-meta (-> parsed
                                                (update :release/id #(or % (random-uuid)))
                                                (assoc :release/created-at (java.util.Date.)))]
                      (response/success release-with-meta {:metrics metrics}))
                    ;; LLM returned content but no parseable release artifact — fail explicitly
                    (response/error "LLM response could not be parsed as release artifact"
                                    {:metrics metrics})))
                (result-boundary/error-response normalized "LLM call failed"))
               (some? codex-answers) (assoc :codex-answers codex-answers)
               (some? codex-answer-log) (assoc :codex-answer-log codex-answer-log)))
            ;; No LLM client — fail explicitly
            (response/error "No LLM backend provided"))))

      :validate-fn validate-release-artifact

      :repair-fn repair-release-artifact})))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Create a releaser
  (def rel (create-releaser))

  ;; Invoke with code artifact
  (specialized/invoke rel
                      {:repository "miniforge-ai/miniforge"}
                      {:code-artifact {:code/files [{:path "src/auth.clj" :action :create}]
                                       :code/summary "Added authentication"}
                       :task-description "Implement user authentication"})

  ;; Validate a release artifact
  (validate-release-artifact
   {:release/id (random-uuid)
    :release/branch-name "feature/add-auth"
    :release/commit-message "feat: add user authentication"
    :release/pr-title "feat: add user authentication"
    :release/pr-description "## Summary\nAdds auth."})
  ;; => {:valid? true, :errors nil}

  ;; Get summary
  (release-summary {:release/id (random-uuid)
                    :release/branch-name "feature/add-auth"
                    :release/pr-title "feat: add user auth"
                    :release/files-summary "1 file created"})

  :leave-this-here)
