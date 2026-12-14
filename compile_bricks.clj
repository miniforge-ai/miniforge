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
(ns compile-bricks
  "Compile the source of every component and base and of the development
   project, whether or not a test loads it. `bb compile` runs this after
   `build/compile-all`, which compiles only the Polylith test runner. A
   stable tag rests on it: N1 §4.2.2 asks that all code compile.

   Usage: clojure -T:build compile-bricks/compile-all"
  (:require
   [babashka.fs :as fs]
   [clojure.tools.build.api :as b]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} class-dir
  "Where the class files go until they are deleted: nothing runs them."
  "target/brick-classes")

(def ^{:stratum 0} source-globs
  "Where the workspace keeps its source: each Polylith brick's `src`, and
   the development project's."
  ["components/*/src" "bases/*/src" "development/src"])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} source-dirs
  "Each source directory under `root`, relative to it and sorted. A brick
   holding only resources has none."
  [root]
  (->> source-globs
       (mapcat (partial fs/glob root))
       (map #(str (fs/relativize root %)))
       sort
       vec))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} compile-all
  "Compile every namespace under `source-dirs` on the development project's
   classpath, which holds every brick and its dependencies. The first that
   does not compile throws, so the process exits non-zero."
  [_]
  (let [dirs (source-dirs ".")]
    (println "Compiling" (count dirs) "source directories...")
    (b/delete {:path class-dir})
    (b/compile-clj {:basis (b/create-basis {:aliases [:dev]}) :src-dirs dirs :class-dir class-dir})
    (b/delete {:path class-dir})
    (println "All workspace source compiled")))
