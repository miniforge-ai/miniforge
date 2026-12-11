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
(ns ai.miniforge.gate.lint.check
  "The :lint check: run each linter the repository declares over the
   changed files it names, and deny with every failing linter's output.

   A repository that declares nothing passes silently; most repositories
   do. A declaration that does not read or does not match its schema
   denies, since the repo asked for a check that cannot run. With no
   worktree or executor to run in, or no base commit to read the
   declaration from, the check is skipped with a warning: the gate never
   guesses, and never reads the declaration from the worktree."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.lint.command :as command]
            [ai.miniforge.gate.lint.declaration :as declaration]
            [ai.miniforge.gate.lint.finding :as finding]
            [ai.miniforge.gate.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} skipped
  "A pass carrying one warning: the check could not run."
  [message-key]
  {:passed?  true
   :warnings [{:type    :lint-skipped
               :message (messages/t message-key)}]})

(defn- ^{:stratum 0} declaration-denial
  "A denial for a declaration at the base that cannot be used: DECL is
   `{:status :unreadable}` or `{:status :invalid :errors e}`."
  [{:keys [status errors]}]
  (let [message-key (if (= :unreadable status) :lint/unreadable :lint/invalid)]
    {:passed? false
     :errors  [{:type    :lint-declaration
                :message (messages/t message-key {:path   declaration/config-path
                                                  :errors (pr-str errors)})}]}))

(defn- ^{:stratum 0} linter-error
  "LINTER run over the changed PATHS it names: its gate error, or nil when
   it names none of them or passed."
  [ctx paths linter]
  (let [files (declaration/linter-paths linter paths)]
    (when (seq files)
      (finding/run-error linter files (command/run-linter ctx linter files)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} declared-result
  "Every declared linter run over the files changed against BASE (only
   NAMED among them, when given). All of them run, so one denial carries
   every failing linter's findings. When git cannot list the changed
   files, the declared check cannot run: denied."
  [ctx base linters named]
  (let [changed (declaration/changed-paths ctx base)
        paths   (if (and changed named) (filterv #{named} changed) changed)
        errors  (if paths
                  (into [] (keep #(linter-error ctx paths %)) linters)
                  [{:type    :lint-unlisted-changes
                    :message (messages/t :lint/no-changes)}])]
    (if (seq errors)
      {:passed? false :errors errors}
      {:passed? true})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-lint
  "Run the linters the repository declares at the task's base commit over
   the files the change touches, or over the one file an artifact names
   as `:artifact/path` (a policy rule's per-file check). See the ns doc
   for each outcome."
  [artifact ctx]
  (let [inspectable? (or (get ctx :execution/execute-fn) (get ctx :execution/worktree-path))
        base         (when inspectable?
                       (git-change/resolve-base ctx (git-change/base-candidates artifact ctx)))
        decl         (when base (declaration/declaration ctx base))]
    (cond
      (not inspectable?)           (skipped :lint/no-worktree)
      (nil? base)                  (skipped :lint/no-base)
      (= :unlisted (:status decl)) (skipped :lint/no-listing)
      (= :absent (:status decl))   {:passed? true}
      (= :declared (:status decl)) (declared-result ctx base (:linters decl)
                                                     (get artifact :artifact/path))
      :else                        (declaration-denial decl))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (check-lint {:code/base-refs ["HEAD"]} {:execution/worktree-path "."})
  :leave-this-here)
