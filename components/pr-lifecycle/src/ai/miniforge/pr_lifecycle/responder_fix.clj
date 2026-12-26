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
(ns ai.miniforge.pr-lifecycle.responder-fix
  "One comment group's fix: its workflow spec, the fix run, and the replies
   that resolve its threads. Split out of
   `ai.miniforge.pr-lifecycle.responder` (rule 210)."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-spec-config :as fix-spec-config]
   [ai.miniforge.pr-lifecycle.github :as github]
   [ai.miniforge.pr-lifecycle.messages :as msg]
   [ai.miniforge.pr-lifecycle.policy-eval.fs :as policy-fs]
   [babashka.process :as process]
   [clojure.string :as str])
  (:import (java.nio.charset StandardCharsets)))

;------------------------------------------------------------------------------ Layer 0

;; Context gathering
(defn- ^{:stratum 0} fetch-pr-diff
  "Fetch the PR diff once for all comment groups, running `gh pr diff` in
   the PR's worktree. Nil when `gh` fails. babashka.process takes its
   options as a leading map; options after the command become arguments."
  [worktree-path pr-number]
  (let [r (process/sh {:dir worktree-path} "gh" "pr" "diff" (str pr-number))]
    (when (zero? (:exit r)) (:out r))))

(defn ^{:stratum 0} bound-diff
  "`diff` unchanged when its UTF-8 encoding is at most `max-bytes` long.
   A longer diff is cut at the last line end within `max-bytes` (or at a
   character boundary when no line ends there), and a line naming the bytes
   kept and the diff's total follows the cut, so the agent sees that the
   diff is incomplete."
  [^String diff max-bytes]
  (let [encoded (.getBytes diff StandardCharsets/UTF_8)
        total   (alength encoded)]
    (if (<= total max-bytes)
      diff
      (let [;; Back off to the first byte of the character that byte
            ;; `max-bytes` falls in: UTF-8 continuation bytes are 10xxxxxx.
            char-start (loop [i max-bytes]
                         (if (and (pos? i) (= 0x80 (bit-and (aget encoded i) 0xC0)))
                           (recur (dec i))
                           i))
            prefix     (String. encoded 0 (int char-start) StandardCharsets/UTF_8)
            line-end   (str/last-index-of prefix "\n")
            kept       (if line-end (subs prefix 0 (inc line-end)) prefix)
            kept-bytes (alength (.getBytes ^String kept StandardCharsets/UTF_8))]
        (str kept
             (when-not (str/ends-with? kept "\n") "\n")
             (msg/system-t :responder/diff-cut {:kept kept-bytes :total total}))))))

(defn- ^{:stratum 0} read-file-content
  "Read a file's content from the worktree. Returns nil if missing, and when
   `policy-fs/safe-worktree-path` refuses the path: a link on it, a `..`
   segment, an absolute path, or git metadata. The worktree holds the PR's
   tree, a fork's included, and a symlink in it can point at any file on
   this host, which would go into the fix agent's prompt."
  [worktree-path path]
  (try
    (some-> (policy-fs/safe-worktree-path worktree-path path) slurp)
    (catch Exception _ nil)))

;; Fix spec generation
(defn ^{:stratum 0} build-fix-spec
  "Build a lightweight workflow spec from review comments on a file.
   Uses :comment-fix workflow (implement + gates only) instead of full SDLC.
   Includes pre-gathered file contents so the explore phase is skipped."
  [{:keys [path description]} context]
  (let [file-content (some #(when (= path (:path %)) (:content %)) (:files context))]
    (cond-> {:spec/title (str "Fix review comments on " path)
             :spec/description (str "Review comments to address on " path ":\n\n" description
                                    (when (:diff context)
                                      (str "\n\n## PR Diff\n```\n" (:diff context) "\n```")))
             :spec/intent {:type :fix :scope [path]}
             :spec/constraints ["Only modify the specific code referenced by the review comments"
                                "Do not change unrelated code"
                                "Maintain existing tests"]
             :workflow/type :comment-fix}
      file-content
      (assoc :task/existing-files [{:path path :content file-content}]))))

;; Reply and resolution
(defn ^{:stratum 0} reply-and-resolve!
  "Reply to a review comment and resolve its conversation thread.
   Returns {:replied? bool :resolved? bool :error string-or-nil}."
  [worktree-path pr-number comment-id message]
  (let [reply-result (github/reply-to-comment worktree-path pr-number comment-id message)
        replied? (dag/ok? reply-result)
        resolve-result (when replied?
                         (let [thread-result (github/get-thread-id worktree-path pr-number comment-id)]
                           (when (dag/ok? thread-result)
                             (github/resolve-conversation
                              worktree-path
                              (get-in thread-result [:data :thread-id])))))
        resolved? (and resolve-result (dag/ok? resolve-result))]
    {:replied? replied?
     :resolved? resolved?
     :error (when-not replied?
              (get-in reply-result [:error :message] "Reply failed"))}))

;; Orchestration primitives
(def ^{:stratum 0} ^:private unsuccessful-statuses
  "Run statuses that are not a fix: a failed run, and one an operator
   cancelled (N2 2.2), which stopped before finishing its work."
  #{:failed :cancelled})

(defn- ^{:stratum 0} fix-result
  "Build a normalized fix result map."
  [path comment-ids succeeded? reply-results error]
  {:path path
   :succeeded? succeeded?
   :comment-ids comment-ids
   :replied? (when reply-results (every? :replied? reply-results))
   :resolved? (when reply-results (every? :resolved? reply-results))
   :error error})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} fix-succeeded?
  "True when a workflow result indicates success or partial success.
   A DAG workflow may fail or be cancelled overall but still produce PRs
   for completed tasks."
  [result]
  (and (map? result)
       (not (:error result))
       (or (not (contains? unsuccessful-statuses (get result :execution/status)))
           (seq (get-in result [:execution/dag-result :pr-infos])))))

(defn ^{:stratum 1} gather-context
  "Gather PR diff and file contents for all comment groups upfront.
   Returns {:diff string :files [{:path :content}]}; the diff is cut to
   `fix-spec-config/max-diff-bytes` by `bound-diff`."
  [worktree-path pr-number groups]
  (let [diff (some-> (fetch-pr-diff worktree-path pr-number)
                     (bound-diff fix-spec-config/max-diff-bytes))
        paths (distinct (map :path groups))
        files (->> paths
                   (map (fn [p] {:path p :content (read-file-content worktree-path p)}))
                   (filter :content)
                   vec)]
    {:diff diff :files files}))

(defn- ^{:stratum 1} run-fix-for-group
  "Run a fix workflow for a comment group. Returns result map or {:error msg}."
  [run-fix-fn group context opts]
  (let [spec (build-fix-spec group context)]
    (try
      (run-fix-fn spec opts)
      (catch Exception e
        {:error (.getMessage e)}))))

(defn- ^{:stratum 1} reply-to-fixed-comments
  "Reply and resolve all comments in a group after a successful fix."
  [worktree-path pr-number comment-ids fix-pr-url]
  (let [message (if fix-pr-url
                  (str "Fixed in " fix-pr-url)
                  "Fixed in latest push. Changes address the review feedback.")]
    (mapv #(reply-and-resolve! worktree-path pr-number % message)
          comment-ids)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} process-comment-group
  "Fix one file's comments, reply on success. Returns fix result map."
  [worktree-path pr-number run-fix-fn context opts {:keys [path comment-ids] :as group}]
  (let [result (run-fix-for-group run-fix-fn group context opts)
        succeeded? (fix-succeeded? result)
        fix-pr-url (first (keep #(get % :pr-url) (get-in result [:execution/dag-result :pr-infos])))]
    (if succeeded?
      (fix-result path comment-ids true
                  (reply-to-fixed-comments worktree-path pr-number comment-ids fix-pr-url) nil)
      (fix-result path comment-ids false nil (get result :error)))))

(comment ::responder-fix)
