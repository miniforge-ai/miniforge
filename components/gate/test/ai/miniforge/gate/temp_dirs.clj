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
(ns ai.miniforge.gate.temp-dirs
  "Temporary directories and files for the gate tests. All of them go under
   one run root, which a shutdown hook deletes when the JVM exits, so test
   runs do not leave them in the system temp directory. Each classloader
   that loads this namespace, such as each project's under `poly test`, makes
   its own run root."
  (:require [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} run-root-prefix
  "A run root's name starts with this, so a root left by a JVM that was
   killed says which tests made it."
  "mf-gate-run")

(defn ^{:stratum 0} cleanup-hook
  "A thread that, when run, deletes ROOT and everything under it. A link
   under ROOT is deleted, not what it points to."
  ^Thread [root]
  (Thread. ^Runnable (fn [] (fs/delete-tree root))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private run-root
  (delay
    (let [root (fs/create-temp-dir {:prefix run-root-prefix})]
      (.addShutdownHook (Runtime/getRuntime) (cleanup-hook root))
      root)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} temp-dir!
  "A new empty directory under the run root, its name starting with PREFIX.
   Returns its path as a string."
  [prefix]
  (str (fs/create-temp-dir {:dir @run-root :prefix prefix})))

(defn ^{:stratum 2} temp-file!
  "A new empty file under the run root, its name starting with PREFIX and
   ending with SUFFIX. Returns its path as a string."
  [prefix suffix]
  (str (fs/create-temp-file {:dir @run-root :prefix prefix :suffix suffix})))
