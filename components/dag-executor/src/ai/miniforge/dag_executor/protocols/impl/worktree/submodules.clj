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
            [ai.miniforge.dag-executor.protocols.impl.worktree.config :as settings]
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

(defn- ^{:stratum 0} rollback! [repo data failed]
  (worktree/remove-worktree (:worktree-path data))
  (worktree/run-git "-C" repo "worktree" "prune")
  (result/err :worktree-submodule-init-failed (if (zero? (:exit failed)) (:out failed) (:err failed))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify! [repo data started timeout-ms]
  (let [status (worktree/run-git {:timeout-ms (remaining-ms started timeout-ms)} "-C" (:worktree-path data)
                                "submodule" "status" "--recursive" "--" ".")]
    (if (ready? status) (result/ok data) (rollback! repo data status))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} initialize! [repo data]
  (let [timeout-ms (settings/submodule-timeout-ms)
        started (System/nanoTime)
        directory (:worktree-path data)
        updated (worktree/run-git {:timeout-ms timeout-ms} "-C" directory
                                  "submodule" "update" "--init" "--recursive" "--checkout" "--" ".")]
    (if-not (zero? (:exit updated))
      (rollback! repo data updated)
      (verify! repo data started timeout-ms))))
