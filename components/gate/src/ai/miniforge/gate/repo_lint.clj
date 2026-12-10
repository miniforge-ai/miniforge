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
(ns ai.miniforge.gate.repo-lint
  "Repo-declared lint gate: runs the lint commands a repository declares
   as `:repo-lint/linters` in its `.miniforge/config.edn` over the files a
   change touches, and denies with their output.

   Task worktrees commit hook-free (`core.hooksPath=/dev/null`), so a
   repo's pre-commit lint never runs on agent commits. This gate runs the
   repo's own check in the implement phase instead, where a denial
   returns its output to the implementer before verify and review spend
   their time. The gate set stays generic: the repo names its tools.

   The check lives in `repo-lint.check`, the declaration and changed files
   in `repo-lint.declaration`, running a linter in `repo-lint.command`,
   and the denial it yields in `repo-lint.finding`. This file only wires
   the gate into the registry.

   Layer 0: Gate registration"
  (:require
   [ai.miniforge.gate.messages :as messages]
   [ai.miniforge.gate.registry :as registry]
   [ai.miniforge.gate.repo-lint.check :as check]))

;------------------------------------------------------------------------------ Layer 0

(defmethod ^{:stratum 0} registry/get-gate :repo-lint
  [_]
  {:name        :repo-lint
   :description (messages/t :repo-lint/description)
   :check       check/check-repo-lint
   :repair      nil})

;; Gate registration
(registry/register-gate! :repo-lint)
