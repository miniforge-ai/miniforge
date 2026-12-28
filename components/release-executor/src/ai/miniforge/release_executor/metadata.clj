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
(ns ai.miniforge.release-executor.metadata
  "Release metadata generation for the release executor.
   Handles invoking the releaser agent and generating fallback metadata."
  (:require
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.redaction.interface :as redaction]
   [ai.miniforge.release-executor.messages :as msg]
   [clojure.string :as str])
  (:import
   [java.nio.charset StandardCharsets]
   [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

;; String utilities
(defn- ^{:stratum 0} default-task-description
  []
  (msg/t :default/task-description))

(defn- ^{:stratum 0} file-label
  [file-count]
  (msg/t (if (= 1 file-count) :pr/file-singular :pr/file-plural)))

(defn ^{:stratum 0} slugify
  "Convert a string to a URL-safe slug.
   Handles basic ASCII transliteration and normalizes spacing."
  [s]
  (let [input (or s (msg/t :default/change))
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

(defn- ^{:stratum 0} first-sentence
  "Extract the first sentence or line from text, capped at max-len chars."
  [text max-len]
  (let [clean (-> (or text "")
                  (str/replace #"\n.*" "")        ;; first line only
                  (str/replace #"\s*-\s.*" "")    ;; strip bullet points
                  (str/replace #"\s*Read source:.*" "") ;; strip "Read source:" hints
                  (str/replace #":\s*$" "")        ;; strip trailing colons
                  (str/replace #"^Create \S+\.\w+ with " "Add ") ;; "Create foo.clj with" → "Add"
                  str/trim)]
    (if (<= (count clean) max-len)
      clean
      (let [truncated (subs clean 0 max-len)
            ;; Cut at last word boundary
            last-space (str/last-index-of truncated " ")]
        (if last-space
          (str (subs truncated 0 last-space) "...")
          (str truncated "..."))))))

;; Workflow data extraction
(defn ^{:stratum 0} extract-review-artifacts
  "Extract review artifacts from workflow artifacts list.
   Returns a seq of review content maps."
  [workflow-artifacts]
  (->> (or workflow-artifacts [])
       (filter #(or (= :review (:type %))
                    (= :review (:artifact/type %))))
       (map (fn [artifact]
              (or (:artifact/content artifact)
                  (:content artifact))))
       (remove nil?)))

(defn ^{:stratum 0} extract-test-artifacts
  "Extract test artifacts from workflow artifacts list.
   Returns a seq of test content maps."
  [workflow-artifacts]
  (->> (or workflow-artifacts [])
       (filter #(or (= :test (:type %))
                    (= :test (:artifact/type %))))
       (map (fn [artifact]
              (or (:artifact/content artifact)
                  (:content artifact))))
       (remove nil?)))

;; PR body formatting
(defn- ^{:stratum 0} format-file-list
  "Format code artifact files as a markdown list."
  [code-artifacts]
  (let [files (mapcat :code/files code-artifacts)]
    (when (seq files)
      (str/join "\n" (map #(str "- `" (:path %) "` (" (name (get % :action :create)) ")") files)))))

(defn- ^{:stratum 0} format-gate-results
  "Format gate results from review artifacts as markdown for the test plan.
   Returns a string of gate result lines, or nil if no gate data."
  [review-artifacts]
  (let [reviews (filter #(contains? % :review/gate-results) review-artifacts)]
    (when (seq reviews)
      (let [latest-review (last reviews)
            gate-results (:review/gate-results latest-review)
            passed (:review/gates-passed latest-review)
            _failed (:review/gates-failed latest-review)
            total (:review/gates-total latest-review)]
        (when (and total (pos? total))
          (let [header (str "**Quality gates**: " passed "/" total " passed")
                gate-lines (when (seq gate-results)
                             (->> gate-results
                                  (map (fn [g]
                                         (let [gate-name (or (:gate/name g) (:name g) "gate")
                                               status (or (:gate/status g) (:status g) :unknown)
                                               icon (case status
                                                      :passed "✅"
                                                      :failed "❌"
                                                      :skipped "⏭️"
                                                      "❓")]
                                           (str "  - " icon " " gate-name))))
                                  (str/join "\n")))]
            (if gate-lines
              (str header "\n" gate-lines)
              header)))))))

(defn- ^{:stratum 0} warning-location
  "Markdown `file:line` prefix for a structured review warning, or empty when
   absent."
  [{:keys [file line]}]
  (if file
    (str "`" file (when line (str ":" line)) "` — ")
    ""))

(def ^{:stratum 0} ^:private review-finding-lists
  "The lists of review findings a PR records, in the order they render: each
   list's catalog header and the review artifact key that holds it. The
   release phase fills :review/out-of-scope-observations with blocking
   findings only."
  [[:pr/known-issues-header :review/warnings]
   [:pr/out-of-scope-findings-header :review/out-of-scope-observations]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} release-branch-name
  "The release branch of one run (and DAG task), the same on every attempt:
   mf/<task slug>-<8 hex digits of a name-based UUID of the run and task
   ids>. A retried or resumed release computes the same name, so it finds
   its branch and PR again instead of making new ones. The description is
   redacted first: a pushed ref is public, and slugify would keep a
   token's payload while dropping the characters redaction matches on."
  [run-id task-id task-description]
  (let [title (first-sentence (redaction/redact (or task-description (default-task-description))) 70)
        id    (UUID/nameUUIDFromBytes
               (.getBytes (pr-str [:release/branch (str run-id) (some-> task-id str)])
                          StandardCharsets/UTF_8))]
    (str "mf/" (slugify title) "-" (subs (str id) 0 8))))

(defn- ^{:stratum 1} records-findings?
  "Whether `review` holds any finding the PR records."
  [review]
  (some (fn [[_ findings-key]] (seq (get review findings-key)))
        review-finding-lists))

(defn- ^{:stratum 1} finding-text
  "Markdown text for one review finding. A structured finding is a map with
   :file/:line/:description; legacy reviewer warnings (and gate-produced
   warnings) arrive as plain description strings — render those verbatim so
   they never collapse to an empty bullet."
  [w]
  (if (map? w)
    (str (warning-location w) (get w :description ""))
    (str w)))

(defn- ^{:stratum 1} render-pr-body
  "Render a structured PR body from available data.

   Arguments:
   - summary        — concise description for the Summary section
   - file-list      — markdown-formatted file list, or nil
   - file-count     — number of files changed
   - review-summary — formatted review summary string, or nil
   - gate-summary   — formatted gate results string, or nil"
  [summary file-list file-count review-summary gate-summary]
  (str (msg/t :pr/summary-section {:summary summary})
       (when file-list
         (msg/t :pr/changes-section {:file-list file-list}))
       (when (and review-summary (not (str/blank? review-summary)))
         (msg/t :pr/review-section {:review-body review-summary}))
       (let [base-plan (msg/t :pr/test-plan-section)
             gate-block (when (and gate-summary (not (str/blank? gate-summary)))
                          (str (msg/t :pr/gate-results-section {:gate-body gate-summary})
                               "\n\n"))]
         (str base-plan
              (when gate-block gate-block)))
       (msg/t :pr/footer {:file-count file-count
                          :file-label (file-label file-count)})))

;; Releaser agent integration
(defn ^{:stratum 1} invoke-releaser
  "Invoke the releaser agent to generate release metadata.

   Returns {:release-meta <map-or-nil>
            :codex-answers <vector-or-nil>
            :codex-answer-log <keyword-or-nil>}
   — :release-meta nil when the agent failed or none was configured
   (caller should use fallback). The §7.7.2 answer-channel keys survive
   a FAILED invocation too: a releaser that answered pegs before erroring
   still made observations the durable consultation record needs.

   Reads `:task/behavior-addendum` from `context` (placed there by the
   release phase via `phase/load-and-filter-behaviors :release`) and
   threads it into the agent input so `releaser.clj` can append it to
   the system prompt. Mirrors the wiring used by review and implement
   so the releaser sees the same compiled policy pack the rest of the
   phases do."
  [releaser code-artifacts task-description context logger]
  (let [llm-backend (:llm-backend context)
        first-artifact (first code-artifacts)
        behavior-addendum (:task/behavior-addendum context)
        input (cond-> {:code-artifact first-artifact
                       :task-description (or task-description
                                             (:code/summary first-artifact)
                                             (default-task-description))}
                behavior-addendum
                (assoc :task/behavior-addendum behavior-addendum))]
    (if (and releaser llm-backend)
      (try
        (let [result ((:invoke-fn releaser)
                      (assoc context :llm-backend llm-backend)
                      input)
              channel (select-keys result [:codex-answers :codex-answer-log])]
          (when logger
            (log/debug logger :release-executor :releaser-invoked
                       {:data {:status (:status result)}}))
          (if (= :success (:status result))
            (assoc channel :release-meta (:output result))
            (do
              (when logger
                (log/warn logger :release-executor :releaser-failed-fallback
                          {:message (msg/t :releaser/failed-fallback)}))
              (assoc channel :release-meta nil))))
        (catch Exception e
          (when logger
            (log/warn logger :release-executor :releaser-exception
                      {:message (.getMessage e)}))
          {:release-meta nil}))
      {:release-meta nil})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} format-review-findings
  "Render the review findings a PR records as markdown lists, or nil when
   there are none: the unresolved non-blocking issues (severities :warning
   and :nit), then the blocking findings on files the task did not change.
   Each item may be a structured issue map ({:file :line :description}) or a
   legacy description string; both render without collapsing to an empty
   bullet. Public so both the PR-body renderer and the docs-file renderer
   present findings identically."
  [review]
  (let [lists (for [[header-key findings-key] review-finding-lists
                    :let [findings (get review findings-key)]
                    :when (seq findings)]
                (str (msg/t header-key {:count (count findings)})
                     (str/join "\n"
                               (map (fn [finding]
                                      (msg/t :pr/review-finding-item
                                             {:item (finding-text finding)}))
                                    findings))))]
    (when (seq lists)
      (str/join "\n\n" lists))))

;------------------------------------------------------------------------------ Layer 3

(defn- ^{:stratum 3} format-review-summary
  "Extract and format the review summary from review artifacts.
   Returns a formatted string or nil when there is neither a summary nor
   any finding to record."
  [review-artifacts]
  (let [reviews (filter #(or (contains? % :review/summary) (records-findings? %))
                        review-artifacts)]
    (when (seq reviews)
      (let [latest-review (last reviews)
            summary (:review/summary latest-review)
            decision (:review/decision latest-review)
            decision-str (when decision
                           (str (msg/t :pr/decision {:decision (name decision)}) "\n\n"))
            summary-str (when (and summary (not (str/blank? summary))) summary)
            findings (format-review-findings latest-review)
            body (str decision-str
                      summary-str
                      (when (and summary-str findings) "\n\n")
                      findings)]
        (when-not (str/blank? body) body)))))

;------------------------------------------------------------------------------ Layer 4

(defn ^{:stratum 4} fallback-release-metadata
  "Generate deterministic release metadata from the task description and artifacts.
   Used when no releaser agent is configured or LLM backend is unavailable.

   Arguments:
   - task-description  — human-readable task description
   - code-artifacts    — seq of code artifact maps with :code/files
   - workflow-data     — optional map with :review-artifacts and :test-artifacts
                         extracted from the workflow state"
  ([task-description code-artifacts]
   (fallback-release-metadata task-description code-artifacts nil))
  ([task-description code-artifacts workflow-data]
   (let [desc (or task-description (default-task-description))
         title (first-sentence desc 70)
         summary (first-sentence desc 200)
         slug (slugify title)
         branch (str "mf/" slug "-" (subs (str (random-uuid)) 0 8))
         file-list (format-file-list code-artifacts)
         file-count (count (mapcat :code/files code-artifacts))
         review-artifacts (:review-artifacts workflow-data)
         review-summary (when (seq review-artifacts)
                          (format-review-summary review-artifacts))
         gate-summary (when (seq review-artifacts)
                        (format-gate-results review-artifacts))
         body (render-pr-body summary
                              file-list file-count
                              review-summary gate-summary)]
     {:release/branch-name branch
      :release/commit-message title
      :release/pr-title title
      :release/pr-body body
      :release/pr-description summary})))

;------------------------------------------------------------------------------ Layer 5

(defn ^{:stratum 5} generate-release-metadata
  "Generate release metadata using releaser agent, falling back to deterministic
   metadata from the task description when no agent or LLM is available.

   Returns {:release-meta <map> :codex-answers <vector-or-nil>
   :codex-answer-log <keyword-or-nil>} — the §7.7.2 answer-channel keys
   ride beside the metadata (including on the fallback path, where they
   come from the failed agent invocation) so the pipeline can surface
   them to the release phase's consultation record.

   Arguments:
   - releaser         — releaser agent map with :invoke-fn, or nil
   - code-artifacts   — seq of code artifact maps
   - task-description — human-readable task description
   - context          — execution context with :llm-backend etc.
   - logger           — logger instance
   - workflow-data    — optional map with :review-artifacts, :test-artifacts"
  ([releaser code-artifacts task-description context logger]
   (generate-release-metadata releaser code-artifacts task-description context logger nil))
  ([releaser code-artifacts task-description context logger workflow-data]
   (let [invoked (invoke-releaser releaser code-artifacts task-description
                                  context logger)]
     (if (:release-meta invoked)
       invoked
       (do
         (when logger
           (log/info logger :release-executor :release/using-fallback-metadata
                     {:message (msg/t :release/using-deterministic-metadata)}))
         (assoc invoked :release-meta
                (fallback-release-metadata task-description code-artifacts
                                           workflow-data)))))))
