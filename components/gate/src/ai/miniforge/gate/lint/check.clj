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

   A repository that declares no linter passes silently, unless it sets
   `:lint/required? true`: then it denies, as does a changed file whose
   extension no declared linter covers. A declaration that does not read
   or does not match its schema denies, since the repo asked for a check
   that cannot run. A failing linter's findings that the base commit
   already reports on the same files are warnings, not denials (see
   lint.base). With no worktree or executor to run in, or no base commit
   to read the declaration from, the check is skipped with a warning: the
   gate never guesses, and never reads the declaration from the worktree.
   The :lint gate denies instead when a git read ended without exiting
   (see `ai.miniforge.gate.lint`)."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.lint.base :as lint-base]
            [ai.miniforge.gate.lint.command :as command]
            [ai.miniforge.gate.lint.declaration :as declaration]
            [ai.miniforge.gate.lint.finding :as finding]
            [ai.miniforge.gate.messages :as messages]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} skipped
  "A pass carrying one warning: the check could not run."
  [message-key]
  {:passed?  true
   :warnings [{:type    :lint-skipped
               :message (messages/t message-key)}]})

(defn- ^{:stratum 0} undeclared-denial
  []
  {:passed? false
   :errors  [{:type    :lint-undeclared
              :message (messages/t :lint/required-undeclared {:path declaration/config-path})}]})

(defn- ^{:stratum 0} uncovered-error
  "The error naming the changed PATHS no linter in DECL covers, or nil
   when DECL does not require the lint or every path is covered."
  [{:keys [linters required?]} paths]
  (when-let [uncovered (when required? (not-empty (declaration/uncovered-paths linters paths)))]
    {:type    :lint-uncovered
     :files   uncovered
     :message (messages/t :lint/uncovered {:path  declaration/config-path
                                           :files (str/join ", " uncovered)})}))

(defn- ^{:stratum 0} declaration-denial
  "A denial for a declaration at the base that cannot be used: DECL is
   `{:status :unreadable}` or `{:status :invalid :errors e}`."
  [{:keys [status errors]}]
  (let [message-key (if (= :unreadable status) :lint/unreadable :lint/invalid)]
    {:passed? false
     :errors  [(cond-> {:type    :lint-declaration
                        :message (messages/t message-key {:path   declaration/config-path
                                                          :errors (pr-str errors)})}
                 (= :unreadable status) (assoc :check/from-failed-read true))]}))

(defn- ^{:stratum 0} linter-entries
  "LINTER run over the changed PATHS it names, and for a linter of the
   whole repository the DELETED paths it names too: nil when it names none
   of them or passed, else its gate errors (`lint-base/outcome`), or a
   warning when the base tree (EXPORT, a delay) already reports all its
   findings, or for a linter of the whole repository, its one entry
   (`lint-base/repository-outcome`)."
  [ctx base export paths deleted linter]
  (let [repository? (= :repository (get linter :scope))
        files       (declaration/linter-paths linter (cond-> paths repository? (into deleted)))
        run         (when (seq files) (command/run-linter ctx linter files))]
    (when (and run (not (finding/passed? run)))
      (if repository?
        [(lint-base/repository-outcome ctx base export linter files run)]
        (lint-base/outcome ctx base export linter files run)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} declared-result
  "Every linter DECL declares, run over the files changed against BASE,
   and a linter of the whole repository over the files deleted too (only
   NAMED among them, when given). All of them run, so one denial
   carries every failing linter's findings, and, when DECL is required,
   the files no linter covers. Findings the base already reports are
   warnings. When git cannot list the changed files, the declared check
   cannot run: denied."
  [ctx base {:keys [linters] :as decl} named]
  (let [only-named  #(if (and % named) (filterv #{named} %) %)
        deleted     (declaration/deleted-paths ctx base)
        paths       (when deleted (only-named (declaration/changed-paths ctx base)))
        gone        (when paths (only-named deleted))
        entries     (lint-base/with-base-tree ctx base #(into [] (mapcat (partial linter-entries ctx base % paths gone)) linters))
        lint-errors (into [] (remove lint-base/base-finding?) entries)
        warnings    (filterv lint-base/base-finding? entries)
        uncovered   (uncovered-error decl paths)
        errors      (if paths
                      (cond-> lint-errors uncovered (conj uncovered))
                      [{:type    :lint-unlisted-changes
                        :message (messages/t :lint/no-changes)
                        :check/from-failed-read true}])]
    (cond-> (if (seq errors) {:passed? false :errors errors} {:passed? true})
      (seq warnings) (assoc :warnings warnings))))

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
        decl         (when base (declaration/declaration ctx base))
        status       (get decl :status)]
    (cond
      (not inspectable?)                         (skipped :lint/no-worktree)
      (nil? base)                                (skipped :lint/no-base)
      (= :unlisted status)                       (skipped :lint/no-listing)
      (and (= :absent status) (:required? decl)) (undeclared-denial)
      (= :absent status)                         {:passed? true}
      (= :declared status)                       (declared-result ctx base decl (get artifact :artifact/path))
      :else                                      (declaration-denial decl))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (check-lint {:code/base-refs ["HEAD"]} {:execution/worktree-path "."})
  :leave-this-here)
