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
   included, reads the same list.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} repository-env-vars
  "What `git rev-parse --local-env-vars` prints: the variables that bind a
   git command to one repository, which git itself clears when it moves
   to another. A child that inherits one (a git hook exports GIT_DIR,
   GIT_INDEX_FILE and others) acts on that repository, not on the
   worktree it runs in. The 15 names of git 2.40 and later, then
   GIT_INTERNAL_SUPER_PREFIX, which git 2.11 through 2.39 also list; the
   same list #2013 strips in the test launchers. A list, not the `GIT_`
   prefix: GIT_SSH_COMMAND, GIT_CONFIG_GLOBAL and the author and
   committer variables bind no repository."
  ["GIT_ALTERNATE_OBJECT_DIRECTORIES" "GIT_CONFIG" "GIT_CONFIG_PARAMETERS"
   "GIT_CONFIG_COUNT" "GIT_OBJECT_DIRECTORY" "GIT_DIR" "GIT_WORK_TREE"
   "GIT_IMPLICIT_WORK_TREE" "GIT_GRAFT_FILE" "GIT_INDEX_FILE"
   "GIT_NO_REPLACE_OBJECTS" "GIT_REPLACE_REF_BASE" "GIT_PREFIX"
   "GIT_SHALLOW_FILE" "GIT_COMMON_DIR" "GIT_INTERNAL_SUPER_PREFIX"])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} without-repository-env
  "ENV (a map, or a java.util.Map such as System/getenv) as a map without
   `repository-env-vars`."
  [env]
  (apply dissoc (into {} env) repository-env-vars))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (without-repository-env {"GIT_DIR" "/elsewhere/.git" "PATH" "/usr/bin"})
  :leave-this-here)
