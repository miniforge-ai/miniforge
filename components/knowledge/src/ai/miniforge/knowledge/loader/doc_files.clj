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
(ns ai.miniforge.knowledge.loader.doc-files
  "Finding a project's instruction files, whatever the case of their names."
  (:require
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^:private ^{:stratum 0} project-doc-paths
  "Project instruction files, each as path segments under the project root.
   Every segment matches case-insensitively, so AGENTS.md and agents.md
   both match on case-sensitive filesystems (Linux) as well as on
   case-insensitive ones (macOS default). .claude/CLAUDE.md is the
   project file Claude Code loads."
  [["agents.md"] ["claude.md"] [".clauderc"] ["claude_instructions.md"]
   [".claude" "claude.md"]])

(defn- ^{:stratum 0} children-named
  "Entries of `dir` whose name equals `entry-name`, ignoring case, sorted
   by name. Listing the directory yields each entry once under its real
   name, whatever the filesystem's case sensitivity. Empty when `dir` is
   not a readable directory."
  [dir ^String entry-name]
  (->> (.listFiles ^java.io.File (io/file dir))
       (filter #(.equalsIgnoreCase entry-name (.getName ^java.io.File %)))
       (sort-by #(.getName ^java.io.File %))))

(defn- ^{:stratum 0} same-file?
  "True when `a` and `b` are the same physical file, through symlinks
   and hard links, on every platform."
  [^java.io.File a ^java.io.File b]
  (java.nio.file.Files/isSameFile (.toPath a) (.toPath b)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} find-ignoring-case
  "Regular files under `root` at `segments`, each segment matched
   ignoring case."
  [root segments]
  (->> segments
       (reduce (fn [dirs segment] (mapcat #(children-named % segment) dirs)) [(io/file root)])
       (filter #(.isFile ^java.io.File %))))

(defn- ^{:stratum 1} distinct-files
  "`files` without later entries that are the same physical file as an
   earlier one, e.g. a CLAUDE.md symlinked or hard-linked to AGENTS.md.
   Pairwise, as there are only a handful of candidates."
  [files]
  (reduce (fn [kept file]
            (if (some #(same-file? % file) kept) kept (conj kept file)))
          [] files))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} project-doc-files
  "The project instruction files under `root`, each physical file once."
  [root]
  (distinct-files (mapcat #(find-ignoring-case root %) project-doc-paths)))
