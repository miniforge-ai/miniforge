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
(ns ai.miniforge.workflow.interface.checkout
  "Public boundary for reading whether a git checkout is clean: the
   status and index listings `dag-one-task` checks a landing with, and
   the index's parser."
  (:require
   [ai.miniforge.workflow.dag-one-task :as one-task]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} status-args
  "The `git status` arguments whose options keep config from hiding a
   change, an untracked-files setting included."
  one-task/status-args)

(def ^{:stratum 0} index-args
  "The `git ls-files -v` arguments that list every tracked file after a
   letter for its state in the index."
  one-task/index-args)

(def ^{:stratum 0} hides-file?
  "True when the output of `index-args` has a file marked assume-unchanged
   or skip-worktree, whose edits `git status` does not report."
  one-task/hides-file?)
