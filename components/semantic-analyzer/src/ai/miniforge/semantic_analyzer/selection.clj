;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.semantic-analyzer.selection
  "What the analyzer judges: which rules need an LLM at all, and which
   files are in a rule's path scope and small enough to send.

   A rule's path scope is `policy-pack/path-in-scope?`, the test the
   workflow gate applies through `filter-applicable-rules`. A second glob
   implementation here would judge a different file set than the gate
   counts: java.nio's `**/*` skips root-level files, so a rule with no
   globs was reported passed for a root file nobody judged.

   A repo scan reads only files Git tracks. A directory walk also reaches
   untracked and gitignored files, such as a local `.env`, and the judge
   copies every selected file into the LLM prompt.

   A rule whose glob does not compile is refused before any file is listed:
   such an exclusion matches nothing, so the files it names would be sent.

   Layer 0: behavioral-rule filtering, path scope, path relativization,
     size predicates, the repository-binding git variables, the work-tree
     and no-symlink checks
   Layer 1: changed-file judgeability and the tracked-file listing (over
     Layer 0)
   Layer 2: repo file selection for one rule (over Layer 1)"
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.policy-pack.interface :as policy-pack]
   [ai.miniforge.semantic-analyzer.limits :as limits]
   [ai.miniforge.semantic-analyzer.messages :as messages]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str])
  (:import
   (java.nio.file Files LinkOption Path)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} behavioral-rules
  "Filter rules to those with :rule/knowledge-content (behavioral/semantic rules).
   These are the rules that need LLM analysis, not mechanical scanning."
  [pack-rules]
  (filterv :rule/knowledge-content pack-rules))

(defn ^{:stratum 0} in-rule-scope?
  "True when `file-path` is inside `rule`'s path scope: it matches one of the
   rule's `:file-globs` (every path does when there are none) and none of its
   `:exclude-globs`."
  [rule file-path]
  (policy-pack/path-in-scope? (get rule :rule/applies-to) file-path))

(defn ^{:stratum 0} relativize
  "The '/'-delimited path of a file relative to a root directory, the form
   `policy-pack/path-in-scope?` matches on every platform."
  [repo-path f]
  (str/join "/" (map str (.relativize (.toPath (io/file repo-path)) (.toPath f)))))

(defn- ^{:stratum 0} under-size-limit?
  "True when a file is under the max size limit."
  [f]
  (< (.length f) limits/max-file-size-bytes))

(defn ^{:stratum 0} file-under-size-limit?
  "True when an in-memory file's content is under the byte size limit. Uses `<`
   to match the repo-scan path's `under-size-limit?` (a file exactly at the
   limit is excluded by both)."
  [content]
  (< (count (.getBytes ^String content "UTF-8")) limits/max-file-size-bytes))

(def ^{:stratum 0} ^:private repository-env-vars
  "What `git rev-parse --local-env-vars` prints, plus GIT_INTERNAL_SUPER_PREFIX:
   the variables that bind git to one repository. A git hook exports some of
   them, and `git ls-files` would then list that repository's index, not the
   scan root's."
  ["GIT_ALTERNATE_OBJECT_DIRECTORIES" "GIT_CONFIG" "GIT_CONFIG_PARAMETERS"
   "GIT_CONFIG_COUNT" "GIT_OBJECT_DIRECTORY" "GIT_DIR" "GIT_WORK_TREE"
   "GIT_IMPLICIT_WORK_TREE" "GIT_GRAFT_FILE" "GIT_INDEX_FILE"
   "GIT_NO_REPLACE_OBJECTS" "GIT_REPLACE_REF_BASE" "GIT_PREFIX"
   "GIT_SHALLOW_FILE" "GIT_COMMON_DIR" "GIT_INTERNAL_SUPER_PREFIX"])

(defn- ^{:stratum 0} own-file?
  "True when `rel-path` under `repo-path` is a regular file reached through no
   symlink, neither the file itself nor a directory above it. Git tracks a link,
   not its target, so a tracked link to an ignored `.env` would carry the `.env`."
  [repo-path rel-path]
  (let [no-opts (make-array LinkOption 0)
        root    (.toRealPath (.toPath (io/file repo-path)) no-opts)
        path    (.resolve root ^String rel-path)]
    (and (Files/isRegularFile path no-opts)
         (= path (.toRealPath ^Path path no-opts)))))

(defn- ^{:stratum 0} inside-work-tree?
  "True when `dir` or a directory above it has a `.git` entry: a checkout's
   directory, or the file a linked worktree carries. Git's own discovery walks
   up for the same entry. Checking the filesystem, not git's localized error
   text, tells a directory outside any repository from a repository git cannot
   read."
  [dir]
  (boolean (some #(.exists (io/file % ".git"))
                 (take-while some? (iterate #(.getParentFile ^java.io.File %)
                                            (.getCanonicalFile (io/file dir)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} tracked-paths
  "The '/'-delimited paths, relative to `repo-path`, that Git tracks under it,
   each once (`git ls-files` lists an unmerged path once per stage). Empty when
   `repo-path` is not a directory inside a git work tree; the compliance
   scanner's repo index covers no files there either. An `:unavailable`
   anomaly carrying git's exit code and stderr when git fails inside a work
   tree, as for a corrupt index or a `safe.directory` refusal, so a scan that
   could not read the repo is not taken for an empty one.

   git gets the environment `shell/sh` would pass, `shell/*sh-env*` when a
   caller binds one and this process's otherwise, less `repository-env-vars`."
  [repo-path]
  (let [dir (io/file repo-path)]
    (if-not (and (.isDirectory dir) (inside-work-tree? dir))
      []
      (let [inherited (update-keys (into {} (or shell/*sh-env* (System/getenv))) name)
            env       (apply dissoc inherited repository-env-vars)
            {:keys [exit out err]} (shell/sh "git" "ls-files" "-z" :dir dir :env env)]
        (if (= 0 exit)
          (distinct (remove empty? (str/split out #"\u0000")))
          (anomaly/anomaly :unavailable
                           (messages/t :selection/listing-failed
                                       {:repo (str dir) :exit exit :stderr (str/trim err)})
                           {:repo-path (str dir) :exit exit :stderr err}))))))

(defn ^{:stratum 1} judgeable-file?
  "True when a changed-file entry has the string path/content shape the judge
   needs and is under the size limit."
  [{:keys [path content]}]
  (and (string? path) (string? content) (file-under-size-limit? content)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} select-files-for-rule
  "Select the files Git tracks under repo-path that are in the rule's path
   scope. Limits to max-files-per-rule, skips files over max-file-size-bytes.
   Returns `policy-pack/scope-glob-anomaly` when one of the rule's
   `:file-globs` or `:exclude-globs` does not compile, before listing any
   file, and `tracked-paths`' anomaly unchanged when git cannot list them."
  [repo-path rule]
  (let [paths (or (policy-pack/scope-glob-anomaly rule) (tracked-paths repo-path))]
    (if (anomaly/anomaly? paths)
      paths
      (->> paths
           (filter #(in-rule-scope? rule %))
           (filter #(own-file? repo-path %))
           (map #(io/file repo-path %))
           (filter under-size-limit?)
           (take limits/max-files-per-rule)))))
