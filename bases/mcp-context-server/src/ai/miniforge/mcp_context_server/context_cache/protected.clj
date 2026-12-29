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
   Another CLI may run no such hook, so the server checks its own writes,
   whichever CLI asked. The rules follow the hook's (`agent.tool-policy/path-refusal` and
   pr-lifecycle's `git-dir`). The protected paths come from the same file,
   config/agent/tool-policy.edn; the code is written again here, because
   the server starts without those components' dependencies. Where a write
   lands and where git keeps the metadata come from `git-dirs`."
  (:require [ai.miniforge.mcp-context-server.context-cache.git-dirs :as git-dirs]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (java.io File)
           (java.nio.file Files Path)))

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

(def ^{:stratum 0} ^:private max-protected-dirs
  "How many directories `linked-config?` reads below names that are
   protected whole. miniforge's session directory has a handful, so a tree
   past this is a link to somewhere else, and is not read to its end."
  1000)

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

(defn- ^{:stratum 0} canonical ^Path [path]
  (.toPath (.getCanonicalFile (io/file (str path)))))

(defn- ^{:stratum 0} below
  "`path` relative to `root`, `/`-separated, or nil when it is not under it."
  [^Path root ^Path path]
  (when (.startsWith path root)
    (str/replace (str (.relativize root path)) "\\" "/")))

;------------------------------------------------------------------------------ Layer 1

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
            (or (below (git-dirs/landing (io/file (str dir) ".git")) reached)
                (some #(every? has? %) git-dir-marks))))
        (take-while #(below root %) (iterate #(.getParent ^Path %) reached))))

(defn- ^{:stratum 1} linked-config?
  "True when one of the policy's config paths in `root` leads to `reached`,
   a canonical path, by a name a protected pattern matches. Each of those
   paths, in any letter case, and each entry of one that is a directory, is
   followed (`git-dirs/landing`); when that leads to `reached` or to a directory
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
         (let [end    (git-dirs/landing (io/file (str root) p))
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
        reached (git-dirs/landing target)
        inside  (below root-c reached)
        dirs    (git-dirs/git-dirs root-c)]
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
