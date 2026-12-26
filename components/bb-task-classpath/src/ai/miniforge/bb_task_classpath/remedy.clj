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
(ns ai.miniforge.bb-task-classpath.remedy
  "What a failed load check says to add to a task's :extra-paths.
   Babashka names a namespace it cannot locate by its classpath path;
   the brick whose src directory holds that path is the entry to add.

   Layer 0: the names Babashka and the workspace use, and taking a
            checkout's path out of a text
   Layer 1: the missing namespace, and the bricks that hold it"
  (:require [clojure.java.io :as io]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} missing-namespace-pattern
  "Babashka's error for a require no classpath entry satisfies. It names
   the .bb file first (`Could not locate a/b_c/d.bb, a/b_c/d.clj or
   ...`), so the group is the classpath path without an extension."
  #"Could not locate (\S+?)\.bb,")

(def ^{:stratum 0} brick-kinds
  "Workspace directories whose subdirectories are bricks, each with its
   own src directory."
  ["components" "bases"])

(def ^{:stratum 0} source-extensions
  "The extensions Babashka tries for a namespace's classpath path."
  [".clj" ".cljc" ".bb"])

(defn ^{:stratum 0} without-root
  "TEXT with REPO-ROOT's absolute path and the separator after it taken
   out, so the paths Babashka prints read the same in every checkout."
  [repo-root text]
  (str/replace (str text)
               (str (.getCanonicalPath (io/file repo-root)) java.io.File/separator)
               ""))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} missing-resource
  "The classpath path, without its extension, of the namespace OUTPUT
   says Babashka could not locate, or nil when OUTPUT names none."
  [output]
  (some->> output (re-find missing-namespace-pattern) second))

(defn ^{:stratum 1} extra-paths-for
  "The directories under REPO-ROOT that put RESOURCE on a classpath: the
   src directory of each brick holding RESOURCE as a source file, relative
   to REPO-ROOT. A brick's resources directory is left out, so whether the
   brick has one does not change what a failure names."
  [repo-root resource]
  (vec (for [kind  brick-kinds
             brick (sort (.list (io/file repo-root kind)))
             :let  [src (str kind "/" brick "/src")]
             :when (some #(.isFile (io/file repo-root src (str resource %)))
                         source-extensions)]
         src)))

(comment
  (missing-resource "Could not locate ai/miniforge/x/interface.bb, ai/miniforge/x/interface.clj")
  (extra-paths-for "." "ai/miniforge/bb_task_classpath/core"))
