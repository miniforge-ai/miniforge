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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-merge
  "The merge of a DAG task's parents into its capsule's workspace, right
   after the bootstrap clone checked out the first of them. It runs in the
   capsule, with no credential: the clone fetched every branch, so each
   parent is already refs/remotes/origin/<branch>. Each parent must be at
   the commit its task pushed, and the capsule's git no older than the
   merge's floor (`git-version/floors`), or nothing is merged. Hooks are off, and
   the only merge drivers are git's built-in ones, since the task images
   configure none. Content a capsule made never reaches host git."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :refer [container-exec-fn sanitize-token]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-version :as git-version]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} merge-env
  ;; git's own messages in English, so an octopus conflict can be told
  ;; from another failure (`octopus-conflict?`).
  {"LC_ALL" "C"})

(defn ^{:stratum 0} parent-ref
  "The remote-tracking ref the bootstrap clone made for `branch`."
  [branch]
  (str "refs/remotes/origin/" branch))

(defn ^{:stratum 0} valid-parent?
  "True for `{:branch b :commit-sha s}` where b is a plain branch name, one
   git's ref-name rules accept with no revision syntax (`~`, `^`, `@{`,
   `:`), so `parent-ref` names a ref; and s is a full commit id. No
   component starts with `.` or ends in `.lock`, and b is not `HEAD` or
   `@`, which name the remote's default branch, not a branch of that name.
   A map is checked before it is destructured: destructuring reads a seq of
   keys and values as a map, so `(:branch \"b\" ...)` would pass."
  [parent]
  (and (map? parent)
       (let [{:keys [branch commit-sha]} parent]
         (and (string? branch)
              (not (str/blank? branch))
              (not (str/starts-with? branch "-"))
              (not (#{"HEAD" "@"} branch))
              (not (re-find #"\.\.|@\{|//|^/|/$|\.$|(^|/)\.|\.lock(/|$)|[\x00-\x20\x7f~^:?*\[\\]" branch))
              (string? commit-sha)
              (some? (re-matches #"[0-9a-f]{40}|[0-9a-f]{64}" commit-sha))))))

(defn ^{:stratum 0} parents-given?
  "True when env-config lists merge parents: any value but nil or an empty
   list. A value that is not a list counts, so it is refused, not skipped."
  [env-config]
  (let [parents (:workspace/merge-parents env-config)]
    (not (or (nil? parents) (and (sequential? parents) (empty? parents))))))

(defn ^{:stratum 0} merge-strategy
  "git's strategy for merging `others` into the checked-out branch: ort
   for one, octopus for more."
  [others]
  (if (= 1 (count others)) "ort" "octopus"))

(defn ^{:stratum 0} merge-commit-message
  "`header` and a line naming each of `parents` and its commit."
  [header parents]
  (str/join "\n" (cons (str header "\n")
                       (map-indexed (fn [i {:keys [branch commit-sha]}]
                                      (messages/t :oci/merge-message-parent
                                                  {:index (inc i) :branch branch :sha commit-sha}))
                                    parents))))

(defn ^{:stratum 0} stdout-line
  "The trimmed stdout of exec result `r`, or nil when it exited non-zero."
  [r]
  (when (zero? (get-in r [:data :exit-code] 1))
    (not-empty (str/trim (get-in r [:data :stdout] "")))))

(def ^{:stratum 0} version-cmd
  "The command that names the capsule's git, checked against the merge's
   floor (`git-version-refusal`)."
  ["git" "--version"])

(defn ^{:stratum 0} rev-parse-cmd
  "The rev-parse of the commit `rev` names. For no such ref it exits 1 and
   prints nothing."
  [rev]
  ["git" "rev-parse" "--verify" "--quiet" (str rev "^{commit}")])

(defn ^{:stratum 0} ref-absent?
  "True for result `r` of a `rev-parse-cmd` that found no such ref: exit 1
   with nothing on stderr. Any other failure is a check that did not run,
   such as an exec into a stopped container or one cut off at its deadline."
  [r]
  (and (= 1 (get-in r [:data :exit-code])) (str/blank? (get-in r [:data :stderr]))))

(defn ^{:stratum 0} check-failure
  "err :merge-parent-check-failed for `command`, a check before the merge of
   `parents` that did not give git's answer, with its result `r`: the exit
   code and the stderr, its credentials masked (`sanitize-token`)."
  [parents command r]
  (let [{:keys [exit-code stderr]} (:data r)]
    (result/err :merge-parent-check-failed
                (messages/t :oci/merge-parent-check-failed {:command (str/join " " command) :exit exit-code})
                {:merge/parents parents :git/command command :git/exit exit-code
                 :git/stderr (sanitize-token (str stderr))})))

(defn ^{:stratum 0} parent-mismatch
  "The error for the first of `parents` whose commit in the workspace
   (`actuals`, in the same order; nil when it did not resolve) is not its
   :commit-sha, or nil when all match. A parent whose task's last push
   failed is not on the remote, or is at an older commit."
  [parents actuals]
  (some (fn [[{:keys [branch commit-sha]} actual]]
          (cond
            (nil? actual)
            (result/err :merge-parent-unresolvable
                        (messages/t :oci/merge-parent-unresolvable {:branch branch})
                        {:merge/parents parents :merge/branch branch})

            (not= commit-sha actual)
            (result/err :merge-parent-stale
                        (messages/t :oci/merge-parent-stale {:branch branch :actual actual :expected commit-sha})
                        {:merge/parents parents :merge/branch branch
                         :merge/expected-sha commit-sha :merge/actual-sha actual})))
        (map vector parents actuals)))

(defn ^{:stratum 0} unmerged-paths
  "The paths in `git ls-files --unmerged -z` output, once each."
  [stdout]
  (->> (str/split (or stdout "") #"\x00")
       (keep #(second (str/split % #"\t" 2)))
       distinct
       vec))

(defn ^{:stratum 0} octopus-conflict?
  "True when an octopus merge of `others` (more than one) stopped at a
   conflict. Octopus leaves no unmerged index entries when a head before
   the last conflicts; git then says the automated merge did not work."
  [others output]
  (and (< 1 (count others))
       (str/includes? output "Automated merge did not work")))

(defn ^{:stratum 0} octopus-conflict-paths
  "The paths octopus names in its content-conflict lines."
  [output]
  (->> (re-seq #"(?m)^ERROR: content conflict in (.+)$" output) (map second) distinct vec))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} merge-cmd
  "The merge of the commits of `others` with commit message `message`.
   Hooks are off (`core.hooksPath`, `--no-verify`), and the flags are the
   host merge's (`pinned-merge-flags` in the workflow), so an image's
   signing or merge settings cannot change it."
  [others message]
  (into ["git" "-c" "core.hooksPath=/dev/null" "merge" "-s" (merge-strategy others)
         "--no-edit" "--no-gpg-sign" "--no-verify" "--no-verify-signatures" "--no-ff" "-m" message]
        (map :commit-sha others)))

(defn ^{:stratum 1} parents-refusal
  "The error for a parent list `merge-parents!` cannot use, or nil: a
   value that is not a list (a set or a map has no order), fewer than two
   parents, one that is not `valid-parent?`, or a first parent other than
   the checked-out `branch`."
  [branch parents]
  (let [data {:merge/parents parents}]
    (cond
      (not (sequential? parents))
      (result/err :merge-parent-invalid (messages/t :oci/merge-parents-not-a-list {:parents (pr-str parents)}) data)

      (< (count parents) 2)
      (result/err :merge-parent-invalid (messages/t :oci/merge-parents-too-few {:count (count parents)}) data)

      (not-every? valid-parent? parents)
      (result/err :merge-parent-invalid
                  (messages/t :oci/merge-parent-invalid {:parent (pr-str (first (remove valid-parent? parents)))})
                  data)

      (not= branch (:branch (first parents)))
      (result/err :merge-parent-invalid
                  (messages/t :oci/merge-first-parent-mismatch {:first (:branch (first parents)) :branch branch})
                  data))))

(defn ^{:stratum 1} git-version-refusal
  "The error for `version-r`, the capsule's `git --version`, when that git
   is older than the merge's floor (`git-version/floors`) or the command did
   not run; nil when the merge may run. Output it cannot parse passes, and
   git's own merge then fails closed if it lacks the strategy."
  [parents version-r]
  (let [version (git-version/version-text version-r)
        floor   (:merge git-version/floors)]
    (cond
      (not (zero? (get-in version-r [:data :exit-code] 1)))
      (check-failure parents version-cmd version-r)

      (git-version/below? version-r floor)
      (result/err :merge-git-too-old
                  (messages/t :oci/merge-git-too-old {:version version :floor (str/join "." floor)})
                  {:merge/parents parents :git/version version}))))

(defn ^{:stratum 1} rev-parse-failure
  "The error for the first of `commands`, each a `rev-parse-cmd`, whose
   result in `results` neither names a commit nor finds the ref absent;
   nil when every one does."
  [parents commands results]
  (some (fn [[command r]]
          (when-not (or (stdout-line r) (ref-absent? r))
            (check-failure parents command r)))
        (map vector commands results)))

(defn ^{:stratum 1} merge-failure
  "The error for a merge of `parents` that exited non-zero with result
   `merge-r`, given the unmerged paths it left (`unmerged`). The output it
   carries has its credentials masked (`sanitize-token`), as a check's
   stderr does; the error is read from the output as git gave it."
  [parents merge-r unmerged]
  (let [{:keys [exit-code stdout stderr]} (:data merge-r)
        others (rest parents)
        output (str stdout "\n" stderr)
        data {:merge/parents parents :merge/strategy (merge-strategy others)
              :git/exit exit-code :git/output (sanitize-token output)}
        conflicts (if (seq unmerged) unmerged (octopus-conflict-paths output))]
    (cond
      (or (seq unmerged) (octopus-conflict? others output))
      (result/err :merge-conflict
                  (messages/t :oci/merge-conflict {:paths (str/join ", " conflicts)})
                  (assoc data :merge/conflicts conflicts))

      (str/includes? output "refusing to merge unrelated histories")
      (result/err :merge-unrelated-histories (messages/t :oci/merge-unrelated-histories) data)

      :else
      (result/err :merge-failed (messages/t :oci/merge-failed {:exit exit-code}) data))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} merge-parents!
  "Merge a DAG task's parents into the workspace at `workdir` in
   `container-name`. env-config's `:workspace/merge-parents` lists every
   parent in order as `{:branch :commit-sha}`, the commit its task pushed
   last; the first is `:branch`, which the bootstrap clone checked out.
   The workspace's HEAD must be at the first parent's commit and each
   other parent's remote-tracking ref at its own; then those commits are
   merged, with commit message `:workspace/merge-message` and a line for
   each parent (`merge-commit-message`). Runs after the bootstrap set the
   workspace's git identity, which the merge commit takes. Returns result
   ok with :merged-parents, ok nil when there are none, or an error:
   :merge-parent-invalid, :merge-git-too-old (the capsule's git is older
   than the merge's floor), :merge-parent-check-failed (a check that did
   not run, with its exit and stderr), :merge-parent-unresolvable (not on
   the remote), :merge-parent-stale (at another commit), :merge-conflict
   (with :merge/conflicts), :merge-unrelated-histories or :merge-failed.
   The caller removes the container on any error."
  [descriptor container-name workdir {:keys [branch] :workspace/keys [merge-parents merge-message] :as env-config}]
  (let [parents (cond-> merge-parents (sequential? merge-parents) vec)
        exec!   (container-exec-fn descriptor container-name workdir)]
    (if-not (parents-given? env-config)
      (result/ok nil)
      (or (parents-refusal branch parents)
          (git-version-refusal parents (exec! version-cmd merge-env))
          (let [commands (mapv rev-parse-cmd (into ["HEAD"] (map (comp parent-ref :branch)) (rest parents)))
                results  (mapv #(exec! % merge-env) commands)]
            (or (rev-parse-failure parents commands results)
                (parent-mismatch parents (mapv stdout-line results))
                (let [header  (or merge-message (messages/t :oci/merge-message))
                      merge-r (exec! (merge-cmd (rest parents) (merge-commit-message header parents)) merge-env)]
                  (if (zero? (get-in merge-r [:data :exit-code] 1))
                    (result/ok {:merged-parents parents})
                    (merge-failure parents merge-r
                                   (unmerged-paths (get-in (exec! ["git" "ls-files" "--unmerged" "-z"] merge-env)
                                                           [:data :stdout])))))))))))
