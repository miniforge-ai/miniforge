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
(ns ai.miniforge.dag-executor.protocols.impl.worktree.boundary.submodules
  "Release partial worktrees before surfacing provisioning failures or cancellation."
  (:require [ai.miniforge.dag-executor.protocols.impl.runtime.process :as process]
            [ai.miniforge.dag-executor.protocols.impl.worktree :as worktree]
            [ai.miniforge.dag-executor.result :as result]
            [ai.miniforge.resource-cleanup.interface :as cleanup]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} remove-owned! [repo data]
  (worktree/remove-worktree (:worktree-path data))
  (worktree/run-git "-C" repo "worktree" "prune"))

(defn- ^{:stratum 0} cancelled? [failed]
  (or (= process/interrupted-exit-code (:exit failed)) (.isInterrupted (Thread/currentThread))))

(defn- ^{:stratum 0} refusal [failed]
  (result/err :worktree-submodule-init-failed (if (zero? (:exit failed)) (:out failed) (:err failed))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} rollback! [repo data failed]
  (let [release (partial remove-owned! repo data)]
    (if (cancelled? failed)
      (cleanup/after-failure! (InterruptedException. (:err failed)) release)
      (do (release) (refusal failed)))))
