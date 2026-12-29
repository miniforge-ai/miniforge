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
(ns ai.miniforge.git-env.interface
  "API surface class 1 (internal domain boundary). The environment
   variables that bind a git command to one repository,
   and an environment without them. Pure data and one pure function with
   no dependencies, so every brick that starts git, babashka tasks
   included, reads the same list."
  (:require
   [ai.miniforge.git-env.core :as core]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} repository-env-vars
  "What `git rev-parse --local-env-vars` prints: the variables that bind a
   git command to one repository, which git itself clears when it moves
   to another. A child that inherits one (a git hook exports GIT_DIR,
   GIT_INDEX_FILE and others) acts on that repository, not on the
   worktree it runs in. A list of 16 names, not the `GIT_` prefix."
  core/repository-env-vars)

(defn ^{:stratum 0} without-repository-env
  "ENV (a map, or a java.util.Map such as System/getenv) as a map without
   `repository-env-vars`."
  [env]
  (core/without-repository-env env))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (without-repository-env {"GIT_DIR" "/elsewhere/.git" "PATH" "/usr/bin"})
  :leave-this-here)
