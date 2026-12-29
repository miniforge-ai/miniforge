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
(ns ai.miniforge.gate.stale-references.check
  "The :stale-references gate: a public name a non-test producer defs that
   a change removes (measured from the task base) fails it where a file
   outside the change still references it -- one importing the producer's
   family, neither a test nor in its component. A removed produced keyword
   found the same way (any file for a namespaced one) only warns. A git
   read that ends without exiting, cannot start or fails denies
   (`git-change/failing-closed`)."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.messages :as messages]
            [ai.miniforge.gate.registry :as registry]
            [ai.miniforge.gate.stale-references :as refs]
            [ai.miniforge.gate.stale-references.repo :as repo]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} removed-per-file
  "Tokens removed from any single producer: produced by a file's before
   and not named by that same file's after (`refs/removed-tokens`, each
   read from its content, not its code).
   `after-of` maps path to after-content; a producer with no
   after-content -- deleted, or unreadable -- has lost every token it had.
   Longest first, deduplicated. Public for tests."
  [befores paths after-of]
  (->> (map (fn [before path]
              (refs/removed-tokens [before] [(get after-of path "")]))
            befores paths)
       (apply concat)
       distinct
       (sort-by (comp - count))
       (take refs/max-tokens)
       vec))

(defn- ^{:stratum 0} stale-message
  [token files survives-in hits]
  (let [message-key (if (refs/keyword-token? token)
                      :stale-references/stale-keyword
                      :stale-references/stale)
        hit-line #(str "\n" (messages/t :stale-references/hit %))]
    (str (messages/t message-key {:token token :files (str/join ", " files)})
         (when (seq survives-in)
           (str " " (messages/t :stale-references/survives {:files (str/join ", " survives-in)})))
         (str/join "" (map hit-line hits)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check-stale-references
  "The gate's check of `artifact`, the implement phase output: its changed
   files are :code/files ({:path :content :action}), else :code/file-paths,
   and every path the worktree has changed against the base. Passes with a
   warning when there is no worktree or no changed file has content before
   or after the change: a deleted producer has lost every name. A git
   read that gives no answer, one in a worktree that is not a git
   repository included, denies (`git-change/failing-closed`). The worktree
   is read on the host by `git -C`, which in a governed run is not the
   capsule checkout `git-change/checked` probes, so the check probes the
   worktree itself: one below its repository's top is refused
   (`git-change/below-top-denial`)."
  [artifact ctx]
  (let [worktree (get ctx :execution/worktree-path)
        files (:code/files artifact)
        ;; After a probe that gives no answer no other read runs; the
        ;; check's result is then replaced by `failing-closed`'s denial.
        prefix (when worktree (some-> (repo/git ctx worktree #{0} "rev-parse" "--show-prefix") str/trim-newline))
        git-ok? (= "" prefix)
        artifact-paths (or (seq (keep :path files)) (:code/file-paths artifact))
        base (when git-ok? (repo/change-base worktree artifact ctx))
        ;; CUMULATIVE: the attempt's artifact plus everything the worktree
        ;; already carries against the base — see repo/worktree-changed-paths.
        paths (vec (distinct (concat artifact-paths
                                     (when git-ok? (repo/worktree-changed-paths ctx worktree base)))))
        artifact-content (into {} (map (juxt :path :content)) files)
        before-of (when (and git-ok? (seq paths))
                    (into {} (keep (fn [path]
                                     (when-let [b (repo/before-content ctx worktree base path)]
                                       [path b])))
                          paths))
        after-of (when (and git-ok? (seq paths))
                   (into {} (keep (fn [path]
                                    (when-let [a (or (get artifact-content path)
                                                     (repo/after-content ctx worktree path))]
                                      [path a])))
                         paths))
        before-code (update-vals before-of refs/code-text)
        after-code (update-vals after-of refs/code-text)
        stale (into []
                    (for [[family {producer-paths :paths}] (refs/producer-families paths before-code)
                          ;; A family nobody names any more (renamed out of
                          ;; the worktree) has NO consumers -- an empty set,
                          ;; so its bare tokens match nothing.
                          :let [own-component (some refs/component-dir producer-paths)
                                consumers (delay (into #{}
                                                       (comp (mapcat #(repo/referencing-files ctx worktree paths %))
                                                             (remove refs/test-path?)
                                                             (remove #(and own-component
                                                                           (str/starts-with? % own-component))))
                                                       (refs/import-needles family)))]
                          token (removed-per-file (map before-of producer-paths) producer-paths after-of)
                          :let [in-scope? (if (refs/namespaced-keyword? token)
                                            (constantly true)
                                            @consumers)
                                hits (into [] (comp (filter in-scope?)
                                                    (keep #(repo/first-hit ctx worktree token %))
                                                    (take refs/max-files-per-token))
                                           (repo/referencing-files ctx worktree paths token))
                                files (mapv :file hits)
                                survives-in (->> after-code
                                                 (keep (fn [[path a]]
                                                         (when (and (not (refs/test-path? path))
                                                                    (refs/token-present? a token))
                                                           path)))
                                                 sort
                                                 (take refs/max-files-per-token)
                                                 vec)]
                          :when (seq files)]
                      {:type :stale-reference
                       :token token
                       :family family
                       :files files
                       :hits hits
                       :survives-in survives-in
                       :message (stale-message token files survives-in hits)}))
        {warned true denied false} (group-by (comp refs/keyword-token? :token) stale)]
    (cond
      (seq prefix)
      (git-change/below-top-denial worktree prefix)

      (empty? paths)
      {:passed? true}

      (nil? worktree)
      {:passed? true
       :warnings [{:type :stale-references-skipped
                   :message (messages/t :stale-references/no-worktree)}]}

      (and (empty? after-of) (empty? before-of))
      {:passed? true
       :warnings [{:type :stale-references-skipped
                   :message (messages/t :stale-references/no-content)}]}

      (seq denied)
      (cond-> {:passed? false :errors denied}
        warned (assoc :warnings warned))

      warned
      {:passed? true :warnings warned}

      :else
      {:passed? true})))

;------------------------------------------------------------------------------ Layer 2

(defmethod ^{:stratum 2} registry/get-gate :stale-references
  [_]
  {:name :stale-references
   :description (messages/t :stale-references/description)
   :check (git-change/failing-closed (partial git-change/marked-per-run check-stale-references)
                                     :stale-references-git-unfinished :stale-references/git-unfinished)
   :repair nil})

;; Registry
(registry/register-gate! :stale-references)
