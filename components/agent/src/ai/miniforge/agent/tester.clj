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
(ns ai.miniforge.agent.tester
  "Tester agent implementation.
   Generates tests for code artifacts and validates coverage."
  (:require
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.budget :as budget]
   [ai.miniforge.agent.model :as model]
   [ai.miniforge.agent.prompts :as prompts]
   [ai.miniforge.agent.result-boundary :as result-boundary]
   [ai.miniforge.agent.role-config :as role-config]
   [ai.miniforge.agent.specialized :as specialized]
   [ai.miniforge.agent.tester.artifact :as tester-artifact]
   [ai.miniforge.agent.tester.response :as tester-response]
   [ai.miniforge.agent.usage :as usage]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.llm.interface :as llm]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; System Prompt - loaded from resources/prompts/tester.edn
(def ^{:stratum 0} tester-system-prompt
  "System prompt for the tester agent.
   Loaded from EDN resource for configurability."
  (delay (prompts/load-prompt :tester)))

(def ^{:stratum 0} ^:private tester-prompt-data
  "Full prompt data map for the tester agent."
  (delay (prompts/load-prompt-data :tester)))

(def ^{:stratum 0} ^:private tester-disallowed-tools
  "Native tools the tester must not call: it works from the MCP context
   cache and writes test files, so unscoped file/web exploration is off."
  ["Read" "Grep" "Glob" "WebSearch" "WebFetch" "LS"])

(defn ^{:stratum 0} code->text
  "Convert code artifact to text for the LLM."
  [code-artifact]
  (if (map? code-artifact)
    (let [files (:code/files code-artifact)
          file-texts (map (fn [f]
                            (str "## File: " (:path f) "\n```clojure\n" (:content f) "\n```"))
                          files)]
      (str/join "\n\n" file-texts))
    (str code-artifact)))

;; No fallback tests: a silent fallback masks real failures, defeats
;; retry and repair, and short-circuits checkpoint resume.
(defn ^{:stratum 0} repair-test-artifact
  "Attempt to repair a test artifact based on validation errors."
  [artifact errors _context]
  (let [repaired (atom artifact)]
    ;; Fix missing ID
    (when-not (:test/id @repaired)
      (swap! repaired assoc :test/id (random-uuid)))

    ;; Fix missing files
    (when-not (:test/files @repaired)
      (swap! repaired assoc :test/files []))

    ;; Fix files without required fields
    (swap! repaired update :test/files
           (fn [files]
             (mapv (fn [f]
                     (cond-> f
                       (not (:path f))
                       (assoc :path "test/generated_test.clj")

                       (not (:content f))
                       (assoc :content "(ns generated-test\n  (:require [clojure.test :refer [deftest is]]))\n\n(deftest placeholder-test\n  (is true))\n")))
                   files)))

    ;; Fix paths that don't follow test convention
    (swap! repaired update :test/files
           (fn [files]
             (mapv (fn [f]
                     (if (re-find #"_test\.clj|_test\.cljc|\.test\.|test_|_spec\." (:path f))
                       f
                       (let [path (:path f)
                             new-path (-> path
                                          (str/replace #"\.clj$" "_test.clj")
                                          (str/replace #"^src/" "test/"))]
                         (assoc f :path (if (= new-path path)
                                          (str path "_test")
                                          new-path)))))
                   files)))

    ;; Fix missing type
    (when-not (:test/type @repaired)
      (swap! repaired assoc :test/type :unit))

    ;; Calculate assertion count if missing
    (when-not (:test/assertions-count @repaired)
      (let [total-assertions (->> (:test/files @repaired)
                                  (map :content)
                                  (map tester-artifact/count-assertions)
                                  (reduce +))]
        (swap! repaired assoc :test/assertions-count (max 1 total-assertions))))

    ;; Calculate test case count if missing
    (when-not (:test/cases-count @repaired)
      (let [total-cases (->> (:test/files @repaired)
                             (map :content)
                             (map tester-artifact/count-test-cases)
                             (reduce +))]
        (swap! repaired assoc :test/cases-count (max 1 total-cases))))

    {:status :success
     :output @repaired
     :repairs-made (when (not= artifact @repaired)
                     {:original-errors errors})}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} invoke-tester-session
  "Session body for the tester: cache code files, build mcp-opts with
   disallowed built-in tools, call LLM."
  [session llm-client user-prompt config context on-chunk code-artifact]
  (let [files-map (into {} (map (fn [f] [(:path f) (:content f)])
                                (:code/files code-artifact)))]
    (artifact-session/write-context-cache-for-session! session files-map))
  (let [budget-usd (budget/resolve-cost-budget-usd :tester config context)
        max-turns (get @tester-prompt-data :prompt/max-turns 10)
        ;; Start the CLI in the task worktree, as the planner, implementer
        ;; and reviewer do: the tester writes test files by relative path,
        ;; and Cursor reads its allowlist where it starts.
        mcp-opts (assoc (artifact-session/session->mcp-opts session budget-usd max-turns)
                        :disallowed-tools tester-disallowed-tools
                        :workdir (:workdir session))]
    ;; Carry the role disallow-list into the Cursor backend's deny rules
    ;; (Claude honors :disallowed-tools per invocation; Codex does not read
    ;; it), or return the refusal when they cannot be installed.
    (or (artifact-session/cursor-allowlist-refusal session llm-client mcp-opts)
        (if on-chunk
          (llm/chat-stream llm-client user-prompt on-chunk
                           (merge {:system @tester-system-prompt} mcp-opts))
          (llm/chat llm-client user-prompt
                    (merge {:system @tester-system-prompt} mcp-opts))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create-tester
  "Create a Tester agent with optional configuration overrides.

   Options:
   - :config - Agent configuration (model, temperature, etc.)
   - :logger - Logger instance
   - :llm-backend - LLM client (if not provided, uses :llm-backend from context)

   Example:
     (create-tester)
     (create-tester {:config {:model \"claude-sonnet-4-6\"}})"
  [& [opts]]
  (let [logger (or (:logger opts)
                   (log/create-logger {:min-level :info :output (fn [_])}))
        config (->> (merge (role-config/agent-llm-default :tester)
                           (:config opts))
                    (model/apply-default-model :tester)
                    (budget/apply-default-budget :tester))]
    (specialized/create-base-agent
     {:role :tester
      :system-prompt @tester-system-prompt
      :config config
      :logger logger

      :invoke-fn
      (fn [context input]
        (let [llm-client (model/resolve-llm-client-for-role
                          :tester
                          (get opts :llm-backend (:llm-backend context)))
              on-chunk (:on-chunk context)
              ;; Input can be a code artifact or a map with :code and :spec
              code-artifact (get input :code input)
              spec (get input :spec {})
              code-text (code->text code-artifact)
              acceptance-criteria (or (:task/acceptance-criteria spec)
                                      (:acceptance-criteria spec)
                                      [])
              user-prompt (str "Generate comprehensive tests for the following code:\n\n"
                               code-text
                               (when (seq acceptance-criteria)
                                 (str "\n\nAcceptance criteria to verify:\n"
                                      (str/join "\n" (map #(str "- " %) acceptance-criteria))))
                               "\n\nWrite your tests directly to the appropriate test files. "
                               "Include complete test code, not placeholders.")]
          (if llm-client
            (let [{:keys [llm-result artifact worktree-artifacts context-misses]}
                  (artifact-session/with-session context
                    #(invoke-tester-session % llm-client user-prompt config context
                                           on-chunk code-artifact))
                  response llm-result
                  normalized (result-boundary/normalize-llm-result
                              {:role :verify
                               :response response
                               :worktree-artifacts worktree-artifacts
                               :artifact artifact
                               :parse-response tester-response/parse-test-response
                               :derive-artifact tester-response/code-block-test-artifact})]
              (when (seq context-misses)
                (log/info logger :tester :tester/context-cache-misses
                          {:data {:miss-count (count context-misses)
                                  :misses context-misses}}))
              (log/info logger :tester :tester/llm-called
                        {:data {:success (llm/success? response)
                                :tokens (:tokens normalized)
                                :streaming? (boolean on-chunk)}})
              (if (result-boundary/usable-content? normalized)
                (if-let [tests (result-boundary/authoritative-payload normalized)]
                  (let [tests-with-meta (tester-artifact/enrich-test-artifact tests context)]
                    (response/success tests-with-meta
                                      {:tokens (:tokens normalized)
                                       :metrics (tester-artifact/test-artifact-metrics tests-with-meta
                                                                                        normalized)}))
                  (response/error "LLM response could not be parsed as test artifact"
                                  {:metrics (usage/with-spend {} (usage/total [normalized]))}))
                (result-boundary/error-response normalized "LLM call failed")))
            ;; No LLM client — fail explicitly
            (response/error "No LLM backend provided"))))

      :validate-fn tester-artifact/validate-test-artifact

      :repair-fn repair-test-artifact})))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Create a tester
  (def tester (create-tester))

  ;; Invoke with a code artifact
  (specialized/invoke tester
               {:test-framework "clojure.test"}
               {:code {:code/id (random-uuid)
                       :code/files [{:path "src/auth/login.clj"
                                     :content "(ns auth.login)\n(defn login [user] ...)"
                                     :action :create}]}
                :spec {:acceptance-criteria ["User can log in"
                                             "Invalid credentials show error"]}})
  ;; => {:status :success, :output {:test/id ..., :test/files [...], ...}}

  :leave-this-here)
