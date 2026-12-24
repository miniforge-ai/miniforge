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
(ns ai.miniforge.agent.curator.evidence
  "File evidence, artifact construction, and conflict checks for curator pipelines."
  (:require [ai.miniforge.agent.artifact-session :as artifact-session]
            [ai.miniforge.agent.file-artifacts :as file-artifacts]
            [ai.miniforge.agent.prompts :as prompts]
            [ai.miniforge.agent.role-config :as role-config]
            [ai.miniforge.llm.interface :as llm]
            [ai.miniforge.repo-index.interface :as messages]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.schema.interface :as schema]
            [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [malli.core :as m]
            [ai.miniforge.agent.scope-paths :as paths]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} FileEntry
  [:map
   [:path [:string {:min 1}]]
   [:content :string]
   [:action [:enum :create :modify :delete]]])

(def ^{:stratum 0} curator-system-prompt
  "System prompt for the curator agent. Loaded from resources/prompts/curator.edn.
   Lazy so deterministic-only mode works without the prompt resource."
  (delay
    (try
      (prompts/load-prompt :curator)
      (catch Exception _ nil))))

;; Deterministic helpers — pure, table-driven where possible
(def ^{:stratum 0} ^:private test-path-patterns
  "Regex set — any match flags a path as test-code for :code/tests-added?.
   Kept as data so the detection is a single `some` over a table, not a
   growing cond ladder."
  [#"(^|/)test/"
   #"(^|/)spec/"
   #"_test\.[A-Za-z0-9]+$"
   #"\.test\.[A-Za-z0-9]+$"
   #"_spec\.[A-Za-z0-9]+$"])

(defn ^{:stratum 0} detect-scope-deviations
  "Return paths in `files` that are not in `intent-scope`. When
   `intent-scope` is nil/empty, returns []."
  [files intent-scope]
  (if (empty? intent-scope)
    []
    (->> files
         (map :path)
         (remove (partial paths/in-scope? intent-scope))
         sort
         vec)))

(defn ^{:stratum 0} detect-language
  "Infer the primary language from the most common file extension.
   Returns nil when no file has a recognizable extension."
  [files]
  (let [extensions (->> files
                        (keep #(second (re-find #"\.([A-Za-z0-9]+)$" (:path % ""))))
                        frequencies)]
    (when (seq extensions)
      (key (apply max-key val extensions)))))

(defn- ^{:stratum 0} action-counts
  "Return a map of action → file count for the given files.
   Canonical action-counting so callers don't scatter `filter #(= :X (:action %))`."
  [files]
  (-> {:create 0 :modify 0 :delete 0}
      (merge (frequencies (map :action files)))))

;; Diff collection — resolves files from multiple possible sources
(defn ^{:stratum 0} files-from-result
  "Extract :code/files from the implementer's result, if already present.
   (The existing file-fallback path may have populated this.)"
  [implementer-result]
  (get-in implementer-result [:output :code/files]))

(defn- ^{:stratum 0} artifact-files
  [artifact]
  (:code/files artifact))

(defn ^{:stratum 0} capsule-collection?
  "True when the curator `input` names a capsule to collect from: its
   executor, execute function, environment and checkout path."
  [{:keys [executor execute-fn env-id worktree-path]}]
  (boolean (and executor execute-fn env-id worktree-path)))

(defn- ^{:stratum 0} executor-worktree-artifact
  [{:keys [executor execute-fn env-id worktree-path base-refs]}]
  (file-artifacts/collect-worktree-files-via-executor
   execute-fn executor env-id worktree-path base-refs))

(defn- ^{:stratum 0} executor-session-artifact
  [{:keys [pre-session-snapshot executor execute-fn env-id worktree-path]}]
  (when pre-session-snapshot
    (file-artifacts/collect-written-files-via-executor
     pre-session-snapshot execute-fn executor env-id worktree-path)))

(defn- ^{:stratum 0} local-worktree-artifact
  [{:keys [worktree-path base-refs]}]
  (file-artifacts/collect-worktree-files worktree-path base-refs))

(defn- ^{:stratum 0} local-session-artifact
  [{:keys [pre-session-snapshot worktree-path]}]
  (file-artifacts/collect-written-files
   (or pre-session-snapshot (file-artifacts/empty-snapshot))
   worktree-path))

(def ^{:stratum 0} non-substantive-paths
  "Paths the curator drops before assessing 'files written.'

   These are runtime/session artifacts miniforge writes as side effects,
   not implementer work. A diff consisting only of these MUST be treated
   as empty — iter 23 receipt: the implementer produced no source, only
   `.miniforge-session-id` got bumped, curator blessed it as an artifact,
   reviewer rejected, release opened an empty-diff PR anyway.

   Add entries here when a new runtime artifact would otherwise count as
   'implementation.'"
  #{".miniforge-session-id"})

;; Optional LLM enrichment
(defn- ^{:stratum 0} build-llm-prompt
  "Build the curator user prompt by assembling message-catalog templates.
   No raw prompt strings in this namespace — all text lives in the
   repo-index message catalog (see resources/config/repo-index/messages/en-US.edn)."
  [files intent-scope spec-description]
  (let [total (count files)
        shown (take 50 files)
        overflow (- total 50)
        section (fn [header body] (str "\n\n## " header "\n\n" body))
        files-list (str/join "\n"
                             (for [f shown]
                               (str "- [" (name (:action f :modify)) "] " (:path f)
                                    " (" (count (:content f "")) " chars)")))]
    (str (messages/t :prompt/curator-intro)
         (section (messages/t :prompt/curator-spec-header)
                  (or spec-description (messages/t :prompt/curator-spec-unknown)))
         (section (messages/t :prompt/curator-scope-header)
                  (if (seq intent-scope)
                    (str/join "\n" (map #(str "- " %) intent-scope))
                    (messages/t :prompt/curator-scope-unknown)))
         (section (str (messages/t :prompt/curator-files-header) " (" total ")")
                  (cond-> files-list
                    (pos? overflow)
                    (str "\n" (messages/t :prompt/curator-files-overflow
                                          {:count overflow}))))
         (section (messages/t :prompt/curator-output-header)
                  (str (messages/t :prompt/curator-output-instruction)
                       "\n\n"
                       (messages/t :prompt/curator-output-example))))))

(defn- ^{:stratum 0} parse-llm-response
  "Extract the curator's EDN report from a free-form LLM response.
   Returns nil on parse failure — caller falls back to deterministic values."
  [content]
  (when (string? content)
    (try
      (let [trimmed (str/trim content)
            candidate (or (re-find #"(?s)\{[^{}]*:summary[^{}]*\}" trimmed)
                          trimmed)
            parsed (edn/read-string candidate)]
        (when (map? parsed) parsed))
      (catch Exception _ nil))))

(defn- ^{:stratum 0} llm-enrichment-fields
  "Project a parsed LLM response onto the :llm/... namespace used by the
   artifact constructor. Driven by a small key-map so additions don't
   grow the conditional tree."
  [parsed]
  (when (map? parsed)
    {:llm/summary   (:summary parsed)
     :llm/breaking? (boolean (:breaking-change? parsed))
     :llm/rationale (:rationale parsed)}))

;; Artifact construction — single source of truth for CuratedArtifact shape
(defn ^{:stratum 0} build-curated-artifact
  "Produce a validated CuratedArtifact from already-computed fields.
   This is the ONLY place the artifact map literal lives — downstream
   code that needs these keys consumes the output of this function."
  [{:keys [files summary tests-added? deviations language enrichment source]}]
  {:code/id (random-uuid)
   :code/files files
   :code/summary summary
   :code/tests-added? tests-added?
   :code/scope-deviations deviations
   :code/breaking-change? (boolean (:llm/breaking? enrichment))
   :code/rationale (:llm/rationale enrichment)
   :code/language language
   :code/curated-at (java.util.Date.)
   :code/curator-source source})

;; Public API
(defn ^{:stratum 0} empty-diff-error
  "Build the terminal 'no files written' error. The :code keyword is the
   stable contract the phase runner branches on to stop retrying."
  [input diagnostic]
  (response/error
   (messages/t :error/curator-no-files-written)
   {:data {:code :curator/no-files-written
           :worktree-path (:worktree-path input)
           :env-id (:env-id input)
           :intent-scope (:intent-scope input)
           ;; Why each collection source came up empty — distinguishes a
           ;; genuine no-write from a capture loss (nil pre-snapshot / wrong
           ;; dir / mode). Computed in the SAME pass as collect-files (no
           ;; second collection / executor IO on the error path).
           :diagnostic diagnostic}}))

;; Merge-resolution method (v2 Stage 2 — spec §6.1.2)
;;
;; The resolution sub-workflow runs an implementer-style agent against a
;; conflicted worktree. Between iterations, this curator method validates
;; whether the agent's edits actually resolved the conflicts and whether
;; it's making progress. The two terminal codes match the spec's curator
;; contract:
;;
;; - :curator/markers-not-resolved — git's conflict markers
;;   (`<<<<<<<`, `=======`, `>>>>>>>`) remain in the merge's conflicted
;;   files (`:scan-paths`). Other files are not scanned: a tracked file
;;   can hold a marker-like line, such as a `====` comment banner.
;;   The agent terminated but didn't finish the job. The loop above
;;   should re-prompt or, on persistent recurrence, terminate.
;; - :curator/recurring-conflict — the conflicted path set this
;;   iteration matches the prior iteration's path set, meaning the
;;   agent isn't making progress. The loop above should terminate
;;   instead of burning the rest of the budget.
;;
;; Both checks operate on pure-data inspections of the worktree state
;; (file scan + path-set comparison). They don't need the agent's
;; narration to fire.
(def ^{:stratum 0} ^:private conflict-marker-re
  "Match a line that begins (column 0, no leading whitespace per git's
   default emit format) with a run of 7+ identical conflict-marker
   characters. The three valid tokens are <<<<<<<, =======, >>>>>>>;
   we match each as a single-character run rather than `[<>=]{7,}`
   so a stray `<>=<>=<` mid-line on a non-marker line doesn't false-
   positive. The 7+ length matches git's default (exactly 7) plus the
   variable-length form git's parser also accepts."
  #"(?m)^(?:<{7,}|={7,}|>{7,})")

(defn ^{:stratum 0} conflicted-paths-via-git-grep
  "Use `git grep` to find tracked files containing conflict markers,
   among `paths` (worktree-relative) or, when `paths` is empty, the
   whole tree. When the worktree is a git tree (always true for v2
   merge-resolution runs — `merge-parent-branches!` creates the
   worktree via `git worktree add`), this is much faster than walking
   the filesystem: git grep skips ignored / untracked files, uses its
   own indexed grep, and avoids slurping vendor / build dirs.
   `--literal-pathspecs` keeps a `[` or `*` in a path from acting as a
   glob, and `-z` keeps the reported paths verbatim.

   Returns the set of relative paths on success, or nil to signal
   'fall back to the file walk' (worktree isn't a git tree, git grep
   isn't available, or some other failure mode)."
  [worktree-path paths]
  (let [argv (cond-> ["git" "-C" (str worktree-path) "--literal-pathspecs"
                      "grep" "--no-color" "-z" "-lE"
                      "^(<<<<<<<|=======|>>>>>>>)"]
               (seq paths) (into (cons "--" paths)))
        r (try
            (apply shell/sh argv)
            (catch Throwable _ nil))]
    (cond
      ;; git grep convention: exit 0 = matches found; 1 = no matches.
      ;; Both are valid 'this worktree is grep-scannable' outcomes.
      (and r (zero? (:exit r)))
      (->> (str/split (str (:out r)) #"\u0000")
           (remove empty?)
           set)

      (and r (= 1 (:exit r)))
      #{}

      ;; Anything else — not a git tree, or git binary missing — bails
      ;; to the caller's fallback path.
      :else nil)))

(defn ^{:stratum 0} worktree-missing-error
  "Terminal error when `worktree-path` is missing or not a directory.
   Surfacing this prevents the silent-success failure mode where a
   misconfigured input would report `:resolution/markers-cleared? true`
   purely because the scanner couldn't find any files (it never
   looked)."
  [worktree-path]
  (response/error
   (messages/t :error/curator-worktree-missing
               {:path (or worktree-path "<nil>")})
   {:data {:code :curator/worktree-missing
           :worktree-path worktree-path}}))

(defn ^{:stratum 0} markers-not-resolved-error
  "Terminal error when conflict markers remain after the agent's
   iteration. `paths` is the set returned by `scan-conflicted-paths`."
  [worktree-path paths]
  (response/error
   (messages/t :error/curator-markers-not-resolved
               {:file-count (count paths)
                :s (if (= 1 (count paths)) "" "s")})
   {:data {:code :curator/markers-not-resolved
           :worktree-path worktree-path
           :conflicted-paths (vec (sort paths))}}))

(defn ^{:stratum 0} recurring-conflict-error
  "Terminal error when the conflict path set is identical to the
   prior iteration's. Signals that the agent has stopped making
   progress; the resolution loop should terminate before exhausting
   the full budget."
  [worktree-path paths]
  (response/error
   (messages/t :error/curator-recurring-conflict
               {:path-count (count paths)
                :s (if (= 1 (count paths)) "" "s")})
   {:data {:code :curator/recurring-conflict
           :worktree-path worktree-path
           :conflicted-paths (vec (sort paths))}}))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} CuratedArtifact
  "Schema for the curator's structured output. Consumed by verify,
   review, release, and PR-doc generation phases."
  [:map
   [:code/id :uuid]
   [:code/files [:vector FileEntry]]
   [:code/summary [:string {:min 1}]]
   [:code/tests-added? :boolean]
   [:code/scope-deviations [:vector :string]]
   [:code/breaking-change? :boolean]
   [:code/rationale {:optional true} [:maybe :string]]
   [:code/language {:optional true} [:maybe :string]]
   [:code/curated-at inst?]
   [:code/curator-source [:enum :deterministic :hybrid]]])

(defn- ^{:stratum 1} test-path?
  "True when `path` matches any of the test-path patterns."
  [path]
  (boolean (some #(re-find % path) test-path-patterns)))

(defn ^{:stratum 1} deterministic-summary
  "Produce a summary string from file counts and actions using the
   :curator/deterministic-summary template in the messages catalog."
  [files]
  (let [n (count files)
        counts (action-counts files)]
    (messages/t :curator/deterministic-summary
                {:total n
                 :s (if (= 1 n) "" "s")
                 :created (:create counts)
                 :modified (:modify counts)
                 :deleted (:delete counts)})))

(defn ^{:stratum 1} files-via-executor
  "Collect files via capsule executor (governed mode)."
  [input]
  (when (capsule-collection? input)
    (artifact-files (or (executor-worktree-artifact input)
                        (executor-session-artifact input)))))

(defn ^{:stratum 1} files-via-local-snapshot
  "Collect files via local git status (non-capsule fallback).

   When `pre-session-snapshot` is missing (the implementer threw before
   propagating it — e.g. supervisor termination in the middle of a stream),
   fall back to an empty snapshot. Task worktrees start clean, so 'every
   dirty file is implementer work' is the right interpretation. Without
   this fallback, the curator emits :curator/no-files-written even when
   the implementer wrote substantive files before the throw — observed
   in the 2026-05-08 dogfood (Run 7 produced 285 LOC that the curator
   rejected because the snapshot path short-circuited)."
  [{:keys [worktree-path] :as input}]
  (when worktree-path
    (artifact-files (or (local-worktree-artifact input)
                        (local-session-artifact input)))))

(defn ^{:stratum 1} substantive-file?
  "True when the file entry represents real implementer work, not a
   runtime/session side-effect. Exposed via the agent interface so
   other phases (e.g. release) can filter the same way."
  [{:keys [path]}]
  (and (string? path)
       (not (contains? non-substantive-paths path))
       (not (.startsWith ^String path ".miniforge/"))))

(defn- ^{:stratum 1} try-llm-chat
  "Call the LLM backend; return parsed EDN response or nil on any failure.
   Isolates the try/catch so the caller has a linear happy-path shape."
  [llm-client system-prompt user-prompt]
  (try
    (let [opts   (merge (role-config/agent-llm-default :curator) {:system system-prompt})
          result (or (artifact-session/cursor-allowlist-refusal nil llm-client opts)
                     (llm/chat llm-client user-prompt opts))]
      (when (llm/success? result)
        (parse-llm-response (llm/get-content result))))
    (catch Exception _ nil)))

(defn ^{:stratum 1} artifact-metrics
  "Standard metrics payload derived from the same action-counts table."
  [files deviations tests-added? source]
  (let [counts (action-counts files)]
    {:files-total (count files)
     :files-created (:create counts)
     :files-modified (:modify counts)
     :files-deleted (:delete counts)
     :scope-deviations (count deviations)
     :tests-added? tests-added?
     :curator-source source}))

(defn- ^{:stratum 1} line-matches-marker?
  "True when `line` matches the conflict-marker pattern. Pulled out so
   the file-streaming reducer below stays focused on the streaming
   plumbing."
  [line]
  (boolean (re-find conflict-marker-re line)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} validate-curated-artifact
  [artifact]
  (if (m/validate CuratedArtifact artifact)
    (schema/valid)
    (schema/invalid (schema/explain CuratedArtifact artifact)
                    {:errors (schema/explain CuratedArtifact artifact)})))

(defn ^{:stratum 2} detect-tests-added
  "True when any file in the diff is a test file."
  [files]
  (boolean (some (comp test-path? :path) files)))

(defn ^{:stratum 2} source-file-count
  "Raw vs substantive count for one collection source's result — so a diff of
   only non-substantive files (e.g. .miniforge-session-id) reads as zero
   substantive, not a misleading non-zero. nil-safe: count/filterv treat a
   nil (didn't-run) source as empty."
  [raw]
  {:raw (count raw)
   :substantive (count (filterv substantive-file? raw))})

(defn ^{:stratum 2} enrich-via-llm
  "Call the LLM backend for a curator report. Returns enrichment fields
   on success, nil otherwise. Deterministic path is the single fallback."
  [llm-client files intent-scope spec-description]
  (when (and llm-client (seq files))
    (let [sys-prompt (or @curator-system-prompt
                         (messages/t :prompt/curator-system-fallback))
          user-prompt (build-llm-prompt files intent-scope spec-description)]
      (llm-enrichment-fields (try-llm-chat llm-client sys-prompt user-prompt)))))

(defn ^{:stratum 2} file-has-conflict-markers?
  "True when `path`'s contents contain a git conflict marker. Streams
   the file line-by-line and short-circuits on the first match — the
   first marker line answers the question, so we never load large
   files into memory just to scan them. Returns false on any read
   failure (file gone, permission denied, binary garbage) since the
   curator can only judge what it can read."
  [path]
  (try
    (and (fs/regular-file? path)
         (with-open [r (io/reader (str path))]
           (boolean (some line-matches-marker? (line-seq r)))))
    (catch Throwable _ false)))
