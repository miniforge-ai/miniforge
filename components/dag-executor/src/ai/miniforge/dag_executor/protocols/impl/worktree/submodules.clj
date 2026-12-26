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
            [ai.miniforge.dag-executor.protocols.impl.worktree.deadline :as deadline]
            [ai.miniforge.dag-executor.result :as result]
            [clojure.string :as str])
  (:import [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} remaining-ms [started timeout-ms]
  (max 1 (- timeout-ms (.toMillis TimeUnit/NANOSECONDS (- (System/nanoTime) started)))))

(defn- ^{:stratum 0} ready? [status]
  (let [stdout (:out status)]
    (and (zero? (:exit status)) (string? stdout)
         (or (empty? stdout) (every? #(str/starts-with? % " ") (str/split-lines stdout))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify! [repo data started timeout-ms deadline-ms]
  (let [status (worktree/run-git (deadline/git-options (remaining-ms started timeout-ms) deadline-ms) "-C" (:worktree-path data)
                                "submodule" "status" "--recursive" "--" ".")]
    (if (ready? status) (result/ok data) (boundary/rollback! repo data status))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} initialize!
  "Check out DATA's worktree's pinned submodules within TIMEOUT-MS, then
   verify them with `submodule status`. Once DEADLINE-MS (nil for none)
   has passed after the checkout, no status runs and DATA comes back
   unverified: the caller, `provision/create-worktree`, then removes the
   worktree and returns :timeout (`by-deadline`), as after its other
   steps. With a deadline both git calls are strict, and a git still
   running at the bound gets the SIGTERM wait (`deadline/git-options`)."
  [repo timeout-ms deadline-ms data]
  (let [started (System/nanoTime)
        directory (:worktree-path data)
        updated (worktree/run-git (deadline/git-options timeout-ms deadline-ms) "-C" directory
                                  "submodule" "update" "--init" "--recursive" "--checkout" "--" ".")]
    (cond
      (not (zero? (:exit updated))) (boundary/rollback! repo data updated)
      (deadline/past? deadline-ms)  (result/ok data)
      :else                         (verify! repo data started timeout-ms deadline-ms))))
