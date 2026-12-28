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
(ns ai.miniforge.dag-executor.protocols.impl.worktree.submodules
  "Bounded checkout and readiness verification for every pinned submodule."
  (:require [ai.miniforge.dag-executor.protocols.impl.worktree :as worktree]
            [ai.miniforge.dag-executor.protocols.impl.worktree.boundary.submodules :as boundary]
            [ai.miniforge.dag-executor.result :as result]
            [clojure.string :as str])
  (:import [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private empty-tree-ids
  "The id git gives a tree with no files, in a SHA-1 and a SHA-256 repository."
  #{"4b825dc642cb6eb9a060e54bf8d69288fbee4904"
    "6ef19b41225c5369f1c104d45d8d85efa9b057b53b14b4b9b939dd74decc5321"})

(def ^{:stratum 0} ^:private unmatched-path-exit-code
  "What git exits with when a path it is given matches no file. A git that was
   interrupted or timed out has another exit code."
  1)

(defn- ^{:stratum 0} remaining-ms [started timeout-ms]
  (max 1 (- timeout-ms (.toMillis TimeUnit/NANOSECONDS (- (System/nanoTime) started)))))

(defn- ^{:stratum 0} ready? [status]
  (let [stdout (:out status)]
    (and (zero? (:exit status)) (string? stdout)
         (or (empty? stdout) (every? #(str/starts-with? % " ") (str/split-lines stdout))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} no-files?
  "True when the commit checked out in `directory` has no files, and so no
   submodules. Any other answer, or none within `timeout-ms`, is false."
  [directory timeout-ms]
  (let [tree (worktree/run-git {:timeout-ms timeout-ms} "-C" directory "rev-parse" "HEAD^{tree}")]
    (contains? empty-tree-ids (str/trim (str (:out tree))))))

(defn- ^{:stratum 1} verify! [repo data started timeout-ms]
  (let [status (worktree/run-git {:timeout-ms (remaining-ms started timeout-ms)} "-C" (:worktree-path data)
                                 "submodule" "status" "--recursive" "--" ".")]
    (if (ready? status) (result/ok data) (boundary/rollback! repo data status))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} initialize!
  "Check out and verify every submodule the worktree's commit pins.

   The `.` selects them all: without it git leaves out those that a
   `submodule.active` setting does not name. Git refuses it when the commit has
   no files, and then there is nothing to initialize."
  [repo timeout-ms data]
  (let [started (System/nanoTime)
        directory (:worktree-path data)
        updated (worktree/run-git {:timeout-ms timeout-ms} "-C" directory
                                  "submodule" "update" "--init" "--recursive" "--checkout" "--" ".")]
    (cond
      (zero? (:exit updated))
      (verify! repo data started timeout-ms)

      (and (= unmatched-path-exit-code (:exit updated)) (no-files? directory (remaining-ms started timeout-ms)))
      (result/ok data)

      :else
      (boundary/rollback! repo data updated))))
