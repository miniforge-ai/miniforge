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
(ns ai.miniforge.gate.lint
  "Lint gate: runs the lint commands a repository declares as
   `:lint/linters` in its `.miniforge/config.edn` over the files a change
   touches, and denies with their output. Miniforge names no linter of its
   own: clj-kondo, stratum-lint or ruff run where a repository declares
   them, and nowhere else.

   Task worktrees commit hook-free (`core.hooksPath=/dev/null`), so a
   repo's pre-commit lint never runs on agent commits. This gate runs the
   repo's own check in the implement phase instead, where a denial
   returns its output to the implementer before verify and review spend
   their time.

   The check lives in `lint.check`, the declaration and changed files
   in `lint.declaration`, running a linter in `lint.command`,
   and the denial it yields in `lint.finding`. This file only wires
   the gate into the registry.

   Layer 0: Gate registration"
  (:require
   [ai.miniforge.gate.lint.check :as check]
   [ai.miniforge.gate.messages :as messages]
   [ai.miniforge.gate.registry :as registry]))

;------------------------------------------------------------------------------ Layer 0

(defmethod ^{:stratum 0} registry/get-gate :lint
  [_]
  {:name        :lint
   :description (messages/t :lint/description)
   :check       check/check-lint
   :repair      nil})

;; Gate registration
(registry/register-gate! :lint)
