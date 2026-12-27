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
(ns ai.miniforge.mcp-context-server.context-cache.protected
  "The worktree paths context_write and context_edit refuse: git metadata,
   and the agent and session config files the tool policy protects.

   A Claude session's hook checks these before a call reaches this server.
   Cursor runs no such hook, and its rules name a tool, not the tool's
   path, so the server checks its own writes, whichever CLI asked. The
   rules follow the hook's (`agent.tool-policy/path-refusal` and
   pr-lifecycle's `git-dir`). The protected paths come from the same file,
   config/agent/tool-policy.edn; the code is written again here, because
   the server starts without those components' dependencies."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (java.io File)
           (java.nio.file Files Path)
           (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private policy
  "{:patterns :paths} from the shipped tool policy: the protected-path
   regexes, over a path relative to the worktree, and the concrete config
   paths they cover. The agent component checks the file's schema. When it is
   not on the classpath, reading it throws, and the write is refused."
  (delay
    (let [{:tool/keys [protected-paths managed-config-paths]}
          (edn/read-string (slurp (io/resource "config/agent/tool-policy.edn")))]
      {:patterns (mapv re-pattern protected-paths) :paths managed-config-paths})))

(def ^{:stratum 0} ^:private max-links
  "How many links `landing` follows on one path: the kernel's own limit,
   which stops a loop of links."
  40)

(def ^{:stratum 0} ^:private max-protected-dirs
  "How many directories `linked-config?` reads below names that are
   protected whole. miniforge's session directory has a handful, so a tree
   past this is a link to somewhere else, and is not read to its end."
  1000)

(def ^{:stratum 0} ^:private git-deadline-ms
  "How long git has to answer `git-dir-args`. It takes milliseconds, but the
   config it reads can be a FIFO no process writes, and git waits on that
   with no end, as would each request after this one."
  10000)

(def ^{:stratum 0} ^:private git-dir-args
  "git command printing the git dir, the common dir and the hooks dir, one
   per line."
  ["git" "rev-parse" "--absolute-git-dir" "--git-common-dir" "--git-path" "hooks"])

(def ^{:stratum 0} ^:private git-dir-count
  "The lines a complete answer to `git-dir-args` has."
  3)

(def ^{:stratum 0} ^:private git-dir-marks
  "Sets of entries that mark a git dir. Git takes no directory for one
   without objects and refs, but those two alone can be anyone's, so a third
   entry that git puts beside or in them is needed too: a common dir can
   lack any one of these, HEAD included. HEAD and commondir are a linked
   worktree's."
  (into [["HEAD" "commondir"]]
        (map #(vector "objects" "refs" %))
        ["HEAD" "config" "hooks" "info" "logs" "packed-refs" "worktrees" "objects/info" "objects/pack"
         "refs/heads" "refs/notes" "refs/remotes" "refs/stash" "refs/tags"]))

(def ^{:stratum 0} ^:private repository-env-vars
  "The variables that would make git answer for another repository."
  ["GIT_DIR" "GIT_WORK_TREE" "GIT_COMMON_DIR" "GIT_CONFIG" "GIT_CONFIG_PARAMETERS" "GIT_CONFIG_COUNT"])

(defn- ^{:stratum 0} canonical ^Path [path]
  (.toPath (.getCanonicalFile (io/file (str path)))))

(defn- ^{:stratum 0} below
  "`path` relative to `root`, `/`-separated, or nil when it is not under it."
  [^Path root ^Path path]
  (when (.startsWith path root)
    (str/replace (str (.relativize root path)) "\\" "/")))

(defn- ^{:stratum 0} landing
  "The canonical path a write to `path` reaches, with each symbolic link on
   it followed whether or not its target exists. `getCanonicalFile` alone
   stops at a dangling link, so it does not show the file a write to the
   link's target would create."
  ^Path [path]
  (let [absolute (.toAbsolutePath (.toPath (io/file (str path))))]
    (loop [cur (.getRoot absolute), parts (map str absolute), hops 0]
      (cond
        (and (Files/isSymbolicLink cur) (< hops max-links))
        (let [target (Files/readSymbolicLink cur)]
          (recur (if (.isAbsolute target) (.getRoot target) (.getParent cur))
                 (concat (map str target) parts)
                 (inc hops)))
        (seq parts)
        (recur (case (first parts)
                 ("" ".") cur
                 ".."     (or (.getParent cur) cur)
                 (.resolve cur ^String (first parts)))
               (rest parts)
               hops)
        :else (.toPath (.getCanonicalFile (.toFile cur)))))))

(defn- ^{:stratum 0} in-repository?
  "True when `root` or a directory above it has a `.git` entry, a link to
   nothing included."
  [^Path root]
  (let [entry? (fn [^Path dir]
                 (let [git (.resolve dir ".git")]
                   (or (Files/isSymbolicLink git) (.exists (io/file (str git))))))]
    (boolean (some entry? (take-while some? (iterate #(.getParent ^Path %) root))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} git-lines
  "The lines `git-dir-args` prints in `root`, or nil when git fails, cannot
   start or is not done by `git-deadline-ms`, when it is killed."
  [root]
  (let [builder (doto (ProcessBuilder. ^java.util.List git-dir-args)
                  (.directory (io/file (str root))))]
    (run! #(.remove (.environment builder) %) repository-env-vars)
    (when-let [^Process git (try (.start builder) (catch java.io.IOException _ nil))]
      (try
        (when (and (.waitFor git git-deadline-ms TimeUnit/MILLISECONDS) (zero? (.exitValue git)))
          (str/split-lines (slurp (.getInputStream git))))
        (finally (.destroyForcibly git))))))

(defn- ^{:stratum 1} git-dirs
  "Where the git dir, common dir and hooks dir of the repository at `root`
   lead (`landing`), as git prints them, since a `.git` file, a linked
   worktree and core.hooksPath each move one. [] outside a repository, nil
   when git cannot answer inside one."
  [^Path root]
  (let [lines (git-lines root)]
    (when (or (= git-dir-count (count lines)) (not (in-repository? root)))
      (mapv #(landing (.resolve root ^String %)) lines))))

(defn- ^{:stratum 1} in-a-git-dir?
  "True when `reached`, a canonical path in `root`, is where the `.git` of a
   directory above it leads, or below there, or is in a directory that has
   one of the `git-dir-marks`, or would once `reached` is written. Git
   answers for the worktree alone, so this finds the metadata of a
   repository nested in it. And no config or hook written here comes into
   effect as a new git dir's: a mark that is a link to nothing counts, so
   the write is refused before the marks are complete."
  [^Path root reached]
  (some (fn [dir]
          (let [written (str (str/lower-case (below dir reached)) "/")
                has?    #(or (str/starts-with? written (str (str/lower-case %) "/"))
                             (.exists (io/file (str dir) %))
                             (Files/isSymbolicLink (.resolve ^Path dir ^String %)))]
            (or (below (landing (io/file (str dir) ".git")) reached)
                (some #(every? has? %) git-dir-marks))))
        (take-while #(below root %) (iterate #(.getParent ^Path %) reached))))

(defn- ^{:stratum 1} linked-config?
  "True when one of the policy's config paths in `root` leads to `reached`,
   a canonical path, by a name a protected pattern matches. Each of those
   paths, in any letter case, and each entry of one that is a directory, is
   followed (`landing`); when that leads to `reached` or to a directory
   above it, the name is its own with the rest of `reached` after it. With
   `.claude` a link to `shared`, `shared/settings.json` is also
   `.claude/settings.json`, whether or not the file exists. A directory
   that a pattern protects whole has its entries followed all the way down,
   wherever they lead, each directory once. Also true when that cannot be told: a directory cannot be listed,
   or there are more than `max-protected-dirs`."
  [root reached]
  (let [{:keys [patterns paths]} @policy
        lower   #(.toLowerCase ^String % java.util.Locale/ROOT)
        ;; [] for what is no directory, nil for one that cannot be listed
        entries (fn [dir]
                  (let [f (io/file (str root) dir)]
                    (if (.isDirectory f)
                      (some->> (.listFiles f) (mapv #(.getName ^File %)))
                      [])))
        tops    (entries "")
        config  (distinct (concat paths (filter (comp (set (map lower paths)) lower) tops)))
        top?    (set config)
        match?  (fn [p] (some #(re-find % p) patterns))
        below?  (fn [p] (match? (str p "/")))] ; what is below p, not p alone
    (or
     (nil? tops)
     (loop [todo config, seen #{}]
       (when-let [[p & more] (seq todo)]
         (let [end    (landing (io/file (str root) p))
               tail   (below end reached)
               whole? (and (below? p) (not (seen end)) (.isDirectory (.toFile end)))
               names  (if (or whole? (top? p)) (entries p) [])]
           (or (and tail (match? (if (= "" tail) p (str p "/" tail))))
               (nil? names)
               (< max-protected-dirs (count seen))
               (recur (into more (map #(str p "/" %) names))
                      (cond-> seen whole? (conj end))))))))))

(defn- ^{:stratum 1} protected-name?
  "True when `rel`, a path relative to the worktree, has a `.git` component
   in any letter case or matches a protected-path pattern."
  [rel]
  (boolean (or (some #(.equalsIgnoreCase ".git" ^String %) (str/split rel #"/"))
               (some #(re-find % rel) (:patterns @policy)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} protected?
  "True when writing `target`, a path in the worktree `root`, would change
   git metadata or a protected config file, by its own name or through a
   link. Also true when that cannot be told, because git does not say where
   the repository's metadata is, and when a dangling link on `target` leads
   out of the worktree, which a canonical path alone does not show."
  [root target]
  (let [given   #(.normalize (.toAbsolutePath (.toPath (io/file (str %)))))
        root-c  (canonical root)
        reached (landing target)
        inside  (below root-c reached)
        dirs    (git-dirs root-c)]
    (boolean
     (or (nil? dirs)
         (nil? inside)
         (some protected-name? (keep identity [(below (given root) (given target)) inside]))
         (in-a-git-dir? root-c reached)
         (linked-config? root-c reached)
         (some #(.startsWith ^Path reached ^Path %) dirs)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (protected? "." "./.git/config")   ; => true
  (protected? "." "./src/a.clj")     ; => false
  :leave-this-here)
