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
   The :lint gate denies instead when a git read gave no answer (see
   `ai.miniforge.gate.lint`).

   A linter can rewrite the files it is given, so it is given only changed
   paths that name a regular, singly linked file at that very path, as a
   formatter is (see lint.path-check). A changed file with more than one
   link, or whose name does not name it as git lists it, cannot be checked,
   so the gate denies with it. The gate names the links and the paths that
   are no regular file, which it leaves out, and denies with them when the
   lint is required."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.lint.base :as lint-base]
            [ai.miniforge.gate.lint.command :as command]
            [ai.miniforge.gate.lint.declaration :as declaration]
            [ai.miniforge.gate.lint.finding :as finding]
            [ai.miniforge.gate.lint.path-check :as path-check]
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

(defn- ^{:stratum 0} left-out-entry
  "The entry naming the changed paths that a linter of the changed files
   in DECL covers but was not given and the gate does not refuse
   (CHANGES, see `checked-changes`): an error when DECL requires the lint,
   else a warning; nil when there are none. A linter of the whole
   repository checks them either way."
  [{:keys [linters required?]} {:keys [changed sorted]}]
  (let [file-linters (remove declaration/repository-linter? linters)
        message-key  (if required? :lint/required-left-out :lint/left-out)]
    (path-check/left-out-entry :lint-left-out message-key file-linters changed (path-check/accounted sorted))))

(defn- ^{:stratum 0} checked-changes
  "The paths the checkout changed and deleted against BASE (only NAMED
   among them, when given), and the ones of each a linter may be given:
   {:changed :deleted :in-place :absent}. Only a linter of the whole
   repository among LINTERS is given deleted paths. Nil when git cannot
   list them or they cannot be checked. :sorted is `path-check/in-place`'s
   answer, :in-place its paths a linter may be given."
  [ctx base linters named]
  (let [only-named #(if (and % named) (filterv #{named} %) %)
        deleted    (only-named (declaration/deleted-paths ctx base))
        changed    (when deleted (only-named (declaration/changed-paths ctx base)))
        givable    (when (some declaration/repository-linter? linters) deleted)
        sorted     (when changed (path-check/in-place ctx changed))
        absent     (when sorted (path-check/absent ctx givable))]
    (when absent
      {:changed changed :deleted deleted :sorted sorted :in-place (get sorted :in-place) :absent absent})))

(defn- ^{:stratum 0} linter-entries
  "LINTER run over the paths of CHANGES (`checked-changes`) it is given:
   the changed ones it names, and for a linter of the whole repository the
   deleted ones too. Nil when it does not run or passed, else its gate
   errors (`lint-base/outcome`), or a warning when the base tree (EXPORT,
   a delay) already reports all its findings, or for a linter of the
   whole repository, its one entry (`lint-base/repository-outcome`). A
   linter of the changed files runs when it is given a path; one of the
   whole repository when it names a changed or deleted path, given or not,
   since the paths only decide that it runs."
  [ctx base export {:keys [changed deleted in-place absent]} linter]
  (let [repo? (declaration/repository-linter? linter)
        files (declaration/linter-paths linter (cond-> in-place repo? (into absent)))
        runs? (seq (if repo? (declaration/linter-paths linter (into changed deleted)) files))
        run   (when runs? (command/run-linter ctx linter files))]
    (when (and run (not (finding/passed? run)))
      (if repo?
        [(lint-base/repository-outcome ctx base export linter files run)]
        (lint-base/outcome ctx base export linter files run)))))

(defn- ^{:stratum 0} refused-entries
  "The errors naming the changed paths that a linter of the changed files
   in DECL covers and that no linter may be given (CHANGES, see
   `checked-changes`), whether or not DECL requires the lint, each kind
   with its error type and message. A linter of the whole repository
   checks them either way."
  [{:keys [linters]} {:keys [sorted]}]
  (path-check/refused-entries {:hard-linked [:lint-hard-linked :lint/hard-linked]
                               :misnamed    [:lint-misnamed :lint/misnamed]}
                              (remove declaration/repository-linter? linters) sorted))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} declared-result
  "Every linter DECL declares, run over the files changed against BASE,
   and a linter of the whole repository over the files deleted too (only
   NAMED among them, when given; see `checked-changes`). All of them run,
   so one denial carries every failing linter's findings, the changed
   files that no linter may be given and the gate refuses
   (`refused-entries`), and, when DECL is required, the files no linter
   covers or could be given. Findings the
   base already reports are warnings, as are, when DECL is not required,
   the files left out. When git cannot list the changed files, or they
   cannot be checked, the declared check cannot run: denied."
  [ctx base {:keys [linters required?] :as decl} named]
  (let [changes     (checked-changes ctx base linters named)
        entries     (lint-base/with-base-tree ctx base #(into [] (mapcat (partial linter-entries ctx base % changes)) linters))
        lint-errors (into [] (remove lint-base/base-finding?) entries)
        uncovered   (uncovered-error decl (get changes :changed))
        left-out    (left-out-entry decl changes)
        refused     (refused-entries decl changes)
        warnings    (cond-> (filterv lint-base/base-finding? entries)
                      (and left-out (not required?)) (conj left-out))
        errors      (if changes
                      (cond-> (into lint-errors refused)
                        uncovered                (conj uncovered)
                        (and left-out required?) (conj left-out))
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
