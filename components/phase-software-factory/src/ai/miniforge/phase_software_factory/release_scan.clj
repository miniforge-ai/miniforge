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
(ns ai.miniforge.phase-software-factory.release-scan
  "Release's git scans, on the host or in a governed run's capsule: the
   work a task branch committed beyond its base commits, the readers both
   scans use, and the failure shape every release scan reports.

   A failed scan is never an empty one: release skips on an empty scan, so
   a git error read as \"no changes\" would complete the release as skipped
   and leave committed work unpublished. Every failure comes back as a
   `:release/git-status-failed` anomaly, which release raises and retries.

   Paths come from `git ... -z`, which never quotes them: without -z git
   wraps a path with non-ASCII bytes in C-style quotes, which names no file
   on disk.

   Only regular files are read. Release ships the committed work as the
   commits themselves; file content feeds the PR metadata and the
   releaser's prompt, so a symlink's target (possibly outside the
   worktree) or a submodule directory must never be read into it. A
   committed entry carries its git mode, and only modes 100644/100755 are
   read. An entry from `git status` has no mode, and the dirty scans guard
   it themselves: release's host scan keeps a symlink's path with empty
   content and never reads it, and the capsule reader skips a symlink
   (`test -L`) and a path that exists but is not a regular file, reading
   it as empty; a missing or unreadable path is a failure.

   A capsule scan reads within capsule-reads.edn's limits (`read-entries`),
   as review and release read implement's recorded files
   (`capsule-checkout/rehydrate-files`). A host scan reads whole.

   The host reader carries no such guard. It only refuses a path whose
   canonical target leaves the worktree: it follows a symlink inside the
   worktree and fails on a directory. It reads only entries already known
   to be regular files (committed entries by git mode), so callers must
   not rely on it to skip symlinks.
   Deletions carry empty content.

   A committed path counts only when a commit other than a checking
   phase's boundary commit touched it. Verify and review only check the
   work; a file their run left in the worktree (a regenerated lockfile, a
   coverage report) is committed at their boundary but is not work to
   release. A boundary commit names every phase whose work it holds (an
   earlier phase whose own persist failed included), and is a checking
   commit only when all of them are checking phases. A commit without the
   phase trailer (the agent's own, or one made before the trailer
   existed) counts.

   Layer 0: failure shapes, output parsing, constants
   Layer 1: argument quoting, host runner, readers, base-diff, read-entry
   Layer 2: capsule runner, first-base-diff, read-entries"
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.agent.interface :as agent]
            [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.phase.interface.boundary-commit :as boundary-commit]
            [ai.miniforge.phase-software-factory.capsule-checkout :as capsule-checkout]
            [ai.miniforge.phase-software-factory.messages :as messages]
            [ai.miniforge.release-executor.interface :as release-executor])
  (:import [java.nio.charset StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} command-failure
  "Failure detail for one scan command, or nil when it exited 0. A capsule
   executor that could not run the command returns `{:ok? false :error ...}`
   with no exit code; a missing exit code counts as failure, as in verify."
  [command exit stderr executor-error]
  (when-not (= 0 exit)
    {:detail (or (not-empty (str/trim (str stderr)))
                 (:message executor-error)
                 (messages/t :release/command-exited {:command command :exit exit}))
     :data   (cond-> {:command command :exit exit :stderr stderr}
               executor-error (assoc :executor/error executor-error))}))

(defn ^{:stratum 0} git-status-failed
  "Anomaly for a working-tree scan that could not run (git exited non-zero,
   the capsule executor failed, or a listed file could not be read).
   Distinct from the terminal `:release/zero-files`: a failed scan says
   nothing about whether there is work to release. `error-release` retries
   it in place like any non-terminal release error (what a held index.lock
   needs). `failure` is `{:detail string :data map}`."
  [root-path {:keys [detail data]}]
  (anomaly/sub-anomaly :unavailable
                       :anomalies.phase/enter-failed
                       (messages/t :release/git-status-failed
                                   {:worktree-path root-path :detail detail})
                       (merge {:type          :release/git-status-failed
                               :phase         :release
                               :worktree-path root-path}
                              data)))

(defn ^{:stratum 0} exception-failure
  "Failure detail for exception `e`, with `data` describing what was run."
  [e data]
  {:detail (or (ex-message e) (.getName (class e)))
   :data   (assoc data :exception/class (.getName (class e)))})

(def ^{:stratum 0} ^:private capsule-read-script
  "The capsule reader's POSIX sh script for the file $1 and a byte count
   $2: a symlink, or a path that exists but is not a regular file, reads as
   empty, its target never followed; anything else is read with
   `gate/base64-head`, at most $2 bytes in base64."
  (str "if [ -L \"$1\" ] || { [ -e \"$1\" ] && [ ! -f \"$1\" ]; }; then :; "
       "else exec " gate/base64-head " \"$1\"; fi"))

(def ^{:stratum 0} ^:private regular-file-modes
  "Git modes of a regular file (plain and executable)."
  #{"100644" "100755"})

(def ^{:stratum 0} ^:private shell-safe-arg
  "Arguments made only of these characters reach `sh -c` unchanged, so they
   are passed unquoted."
  #"[A-Za-z0-9_./:=@%+-]+")

(def ^{:stratum 0} ^:private checking-phases
  "Phases whose boundary commits hold no work to release: they check the
   work, and anything they leave in the worktree is a by-product."
  #{"verify" "review"})

(def ^{:stratum 0} ^:private boundary-log-format
  "`git log -z --format` for `boundary-commits`: each commit's sha, a NUL,
   then the values of its phase trailers joined by commas (empty without
   one)."
  (str "--format=%H%x00%(trailers:key=" boundary-commit/phase-trailer-key
       ",valueonly,separator=%x2C)"))

(defn- ^{:stratum 0} boundary-commits
  "Parse `git log -z` output written with `boundary-log-format` into
   {:sha :phases} per commit, `:phases` the set of phase names its
   trailers carry. With -z the fields and the commits are NUL-separated,
   and neither field can hold a NUL."
  [out]
  (->> (str/split (or out "") #"\u0000" -1)
       (partition 2)
       (mapv (fn [[sha trailers]]
               {:sha    (str/trim sha)
                :phases (into #{} (comp (map str/trim) (remove str/blank?))
                              (str/split trailers #","))}))))

(defn- ^{:stratum 0} checking-commit?
  "True when `commit` is a boundary commit holding only the work of
   `checking` phases."
  [{:keys [phases]} checking]
  (and (seq phases) (every? checking phases)))

(defn- ^{:stratum 0} commit-paths
  "The set of paths the commits `shas` touched, read with `run`, or the
   `{:failure f}` of the first git command that failed. Each commit is
   diffed against its first parent, so a merge contributes what it brought
   into the branch, not the branch's own commits seen from the other side."
  [run shas]
  (reduce (fn [paths sha]
            (let [{:keys [failure out] :as result}
                  (run ["diff-tree" "-r" "-z" "--no-renames" "--name-only" (str sha "^") sha])]
              (if failure
                (reduced result)
                (into paths (remove empty?) (str/split (or out "") #"\u0000")))))
          #{}
          shas))

(defn- ^{:stratum 0} raw-z-entries
  "Parse `git diff --raw --no-renames -z` output into
   {:status :mode :path} entries, `:mode` being the worktree side's. With
   -z each record is `:<old-mode> <new-mode> <old-sha> <new-sha> <status>`
   and its path as separate NUL-terminated fields, the path never quoted."
  [out]
  (->> (str/split (or out "") #"\u0000")
       (remove empty?)
       (partition 2)
       (mapv (fn [[record path]]
               (let [[_old-mode new-mode _old-sha _new-sha status]
                     (str/split (subs record 1) #" ")]
                 {:status status :mode new-mode :path path})))))

(defn- ^{:stratum 0} entry-action
  "The :code/files action for a git status letter (A added, D deleted;
   anything else is a modification)."
  [status]
  (case (first status)
    \A :create
    \D :delete
    :modify))

(defn ^{:stratum 0} missing-commit?
  "True when a `rev-parse --verify --quiet` result says the ref names no
   commit here: it exits 1 and prints nothing. An exit 1 that printed
   something (a capsule whose container is gone also exits 1) is a
   failure."
  [{:keys [exit out err]}]
  (and (= 1 exit) (str/blank? out) (str/blank? err)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} shell-arg
  "`arg` for a `sh -c` command line, quoted unless it is shell-safe."
  [arg]
  (if (re-matches shell-safe-arg arg) arg (agent/shell-quote arg)))

(defn ^{:stratum 1} host-runner
  "Run git with `args` in `root-path` on the host: {:exit :out :err :failure}.
   git runs with `release-executor/local-git-env`: a git hook exports
   GIT_DIR and GIT_WORK_TREE, and a git that inherits them acts on the
   hook's repository instead of `root-path`."
  [root-path]
  (fn [args]
    (let [command (str/join " " (cons "git" args))]
      (try
        (let [{:keys [exit out err]} (apply shell/sh "git"
                                            (concat args [:dir root-path
                                                          :env (release-executor/local-git-env)]))]
          {:exit exit :out out :err err :failure (command-failure command exit err nil)})
        (catch Exception e
          {:failure (exception-failure e {:command command})})))))

(defn ^{:stratum 1} host-reader
  "Read `path` under `root-path` on the host: {:content s} or {:failure f}.
   Refuses a path whose canonical target leaves `root-path` (a symlink out
   of the worktree). It follows a symlink inside the worktree and fails on a
   directory: pass it only paths known to be regular files. It reads the
   whole file; the byte cap it is passed applies to a capsule read only."
  [root-path]
  (fn [path _max-bytes]
    (try
      (let [root   (.getCanonicalFile (io/file root-path))
            target (.getCanonicalFile (io/file root-path path))]
        (if (.startsWith (.toPath target) (.toPath root))
          {:content (slurp target)}
          {:failure {:detail (messages/t :release/path-outside-worktree {:path path})
                     :data   {:path path}}}))
      (catch Exception e
        {:failure (exception-failure e {:path path})}))))

(defn ^{:stratum 1} capsule-reader
  "Read at most `max-bytes` plus one byte of `path` under `workdir` inside a
   capsule: {:content s :byte-count n} or {:failure f}. A symlink, or a path
   that exists but is not a regular file (a directory, a FIFO a read would
   block on), reads as empty: a symlink's target is never followed.
   Anything else is read with `gate/base64-head`, so a missing or
   inaccessible path, or a read that fails partway, fails instead of
   reading as empty or short. n is the bytes read: the executors return
   stdout decoded as UTF-8, so the bytes come back in base64."
  [execute-fn executor env-id workdir]
  (fn [path max-bytes]
    (let [command (str "sh -c " (agent/shell-quote capsule-read-script) " sh "
                       (agent/shell-quote (str workdir "/" path)) " " (inc max-bytes))]
      (try
        (let [result  (execute-fn executor env-id command {:workdir workdir})
              exit    (get-in result [:data :exit-code])
              failure (command-failure command exit (get-in result [:data :stderr]) (:error result))
              bytes   (when-not failure (gate/decode-base64 (get-in result [:data :stdout] "")))]
          (cond
            failure      {:failure failure}
            (nil? bytes) {:failure {:detail (messages/t :release/capsule-read-undecodable {:path path})
                                    :data   {:command command}}}
            :else        {:content    (String. ^bytes bytes StandardCharsets/UTF_8)
                          :byte-count (alength ^bytes bytes)}))
        (catch Exception e
          {:failure (exception-failure e {:command command})})))))

(defn- ^{:stratum 1} base-diff
  "The substantive {:status :mode :path} entries the worktree differs by
   from commit `sha`; nil when `sha` names no commit in this repository (an
   older base a fresh clone never fetched); a `:release/git-status-failed`
   anomaly when git fails. When a checking phase's boundary commit is
   among the commits since `sha`, only paths another of those commits
   touched are kept."
  [run root-path sha]
  (let [verified (run ["rev-parse" "--verify" "--quiet" (str sha "^{commit}")])
        diffed   (delay (run ["diff" "--raw" "--no-renames" "-z" sha "--"]))
        logged   (delay (run ["log" "-z" boundary-log-format (str sha "..HEAD") "--"]))
        commits  (delay (boundary-commits (:out @logged)))
        ;; nil when no commit is excluded: every changed path counts.
        work     (delay (when (some #(checking-commit? % checking-phases) @commits)
                          (commit-paths run (->> @commits
                                                 (remove #(checking-commit? % checking-phases))
                                                 (map :sha)))))]
    (cond
      (missing-commit? verified) nil
      (:failure verified)        (git-status-failed root-path (:failure verified))
      (:failure @diffed)         (git-status-failed root-path (:failure @diffed))
      (:failure @logged)         (git-status-failed root-path (:failure @logged))
      (:failure @work)           (git-status-failed root-path (:failure @work))
      :else                      (filterv #(and (agent/substantive-file? %)
                                                (or (nil? @work) (contains? @work (:path %))))
                                          (raw-z-entries (:out @diffed))))))

(defn- ^{:stratum 1} read-entry
  "{:file entry :bytes n}: the :code/files entry for one {:status :mode
   :path} entry and the bytes read for it, or a `:release/git-status-failed`
   anomaly when its file cannot be read. A regular file, or an entry with no
   mode (from git status), is read with `read-file` at `max-bytes`; a
   deletion, symlink or submodule carries empty content."
  [read-file root-path max-bytes {:keys [status mode path]}]
  (let [action  (entry-action status)
        read?   (and (not= :delete action)
                     (or (nil? mode) (contains? regular-file-modes mode)))
        {:keys [content failure byte-count]} (when read? (read-file path max-bytes))]
    (if failure
      (git-status-failed root-path failure)
      {:file {:path path :content (or content "") :action action} :bytes (or byte-count 0)})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} capsule-runner
  "Run git with `args` in `workdir` inside a capsule through `execute-fn`
   (dag-executor's execute! signature): {:exit :out :err :failure}. The
   command runs under `sh -c`, so an argument that is not shell-safe is
   quoted."
  [execute-fn executor env-id workdir]
  (fn [args]
    (let [command (str/join " " (map shell-arg (cons "git" args)))]
      (try
        (let [result (execute-fn executor env-id command {:workdir workdir})
              exit   (get-in result [:data :exit-code])
              err    (get-in result [:data :stderr])
              out    (get-in result [:data :stdout] "")]
          {:exit exit :out out :err err
           :failure (command-failure command exit err (:error result))})
        (catch Exception e
          {:failure (exception-failure e {:command command})})))))

(defn ^{:stratum 2} first-base-diff
  "The substantive entries the worktree differs by from the first of
   `base-shas` that is a commit here; [] when it differs by none (or no
   sha is a commit here); a `:release/git-status-failed` anomaly when git
   fails. The first commit found decides, an empty diff included: a later
   sha is only a fallback for an earlier one the repository lacks, so work
   a repair reverted is not counted against a newer base."
  [run root-path base-shas]
  (or (some #(base-diff run root-path %) base-shas) []))

(defn ^{:stratum 2} read-entries
  "`:code/files` for `entries` (see read-entry), or the first entry's
   anomaly. `limits`, capsule-reads.edn's for a capsule scan and nil for a
   host one, bound the reading as `capsule-checkout/rehydrate-files`'s:
   more entries than :capsule/max-files are refused before any read; each
   file is read at the smaller of :capsule/max-file-bytes and what is left
   of :capsule/max-total-bytes, and the first past that cap stops the scan
   with an :exhausted anomaly naming the limit that set it."
  [read-file root-path entries limits]
  (let [{:capsule/keys [max-file-bytes max-total-bytes]} limits
        step (fn [{:keys [files left]} entry]
               (let [cap  (when limits (min max-file-bytes left))
                     read (read-entry read-file root-path cap entry)]
                 (cond
                   (anomaly/anomaly? read)        (reduced read)
                   (and cap (< cap (:bytes read))) (reduced (capsule-checkout/past-cap limits cap
                                                                                       (get-in read [:file :path])))
                   :else                          {:files (conj files (:file read))
                                                   :left  (when limits (- left (:bytes read)))})))]
    (or (when limits (capsule-checkout/too-many-files limits (count entries)))
        (let [result (reduce step {:files [] :left max-total-bytes} entries)]
          (if (anomaly/anomaly? result) result (:files result))))))

(comment
  (read-entries (host-reader ".") "."
                (first-base-diff (host-runner ".") "." ["HEAD"]) nil))
