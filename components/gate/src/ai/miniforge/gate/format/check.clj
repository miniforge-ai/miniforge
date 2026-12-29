;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.gate.format.check
  "The :format check: run each formatter the repository declares, in
   declared order, over the changed files it covers, so each formatter
   sees what the one before it wrote. A formatter's `:command` rewrites
   those files where the checkout is, and the phase's boundary commit
   keeps what it wrote.

   The declaration is `:format/formatters` in `.miniforge/config.edn`, read
   at the task's base commit as `:lint/linters` is (see lint.declaration),
   and its commands run as declared linters do (see lint.command). A
   formatter is given only changed paths that name a regular file at that
   very path in the checkout, never a link to another, and never a path
   text could not carry unchanged, so it rewrites only what the change
   touched (see lint.path-check). A changed file with more than one link,
   or whose name does not name it as git lists it, cannot be formatted, so
   the gate denies with it; a warning names the other changed paths a
   formatter covers but was not given. A repository that declares no formatter passes,
   untouched. A formatter that exits nonzero or does not finish denies
   with its output, as does a declaration that does not read or does not
   match its schema; one stopped for writing more output than the gate
   keeps did not finish either. With
   no worktree or executor to run in, or no base commit to read the
   declaration from, the check is skipped with a warning. The denials for
   a declaration that does not read and for changed files git cannot list
   are marked :check/from-failed-read, so a gate whose read did not
   finish holds only its unfinished error (`git-change/checked`)."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.lint.command :as command]
            [ai.miniforge.gate.lint.declaration :as declaration]
            [ai.miniforge.gate.lint.finding :as finding]
            [ai.miniforge.gate.lint.path-check :as path-check]
            [ai.miniforge.gate.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Formatter
  "One declared formatter: a `:lint/linters` entry without `:scope`. Its
   `:command` rewrites the files it is given, so it has no whole-repository
   mode, and a declaration naming one does not match."
  (into [:map {:closed true}] (remove (comp #{:scope} first)) (drop 2 declaration/Linter)))

(def ^{:stratum 0} formatter-kind
  "How a formatter's failed run reads (see `finding/lint-kind`). A
   formatter's output is not what it found, so one stopped for writing
   more than the gate keeps never finished either, and may have left a
   file partly rewritten."
  {:type       :format-failed
   :messages   {:exited      :format/failed
                :overflowed  :format/overflowed
                :timed-out   :format/timed-out
                :interrupted :format/interrupted
                :not-started :format/not-started
                :killed      :format/killed}
   :unfinished #{:timed-out :interrupted :not-started :overflowed}})

(defn- ^{:stratum 0} skipped
  "A pass carrying one warning: the check could not run."
  [message-key]
  {:passed?  true
   :warnings [{:type    :format-skipped
               :message (messages/t message-key)}]})

(defn- ^{:stratum 0} with-warning
  "RESULT with WARNING as its one warning, when there is one."
  [result warning]
  (cond-> result warning (assoc :warnings [warning])))

(defn- ^{:stratum 0} denied
  "A denial carrying one error of ERROR-TYPE, its message MESSAGE-KEY
   filled with PARAMS."
  [error-type message-key params]
  {:passed? false
   :errors  [{:type    error-type
              :message (messages/t message-key params)}]})

(defn- ^{:stratum 0} from-failed-read
  "DENIAL with its errors marked :check/from-failed-read: a read that
   failed or did not finish made them."
  [denial]
  (update denial :errors (partial mapv #(assoc % :check/from-failed-read true))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Declaration
  "The config key the :format gate reads."
  [:map [:format/formatters {:optional true} [:vector Formatter]]])

(defn- ^{:stratum 1} formatter-error
  "FORMATTER run over the changed PATHS it covers: nil when it covers none
   of them or exited 0, else its gate error."
  [ctx paths formatter]
  (when-let [files (not-empty (declaration/linter-paths formatter paths))]
    (finding/run-error formatter-kind formatter files (command/run-linter ctx formatter files))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-format
  "Run the formatters the repository declares at the task's base commit
   over the files the change touches. Every formatter runs, so one denial
   carries every failing formatter's output. See the ns doc for each
   outcome."
  [artifact ctx]
  (let [inspectable? (or (get ctx :execution/execute-fn) (get ctx :execution/worktree-path))
        base         (when inspectable?
                       (git-change/resolve-base ctx (git-change/base-candidates artifact ctx)))
        declared     (when base
                       (declaration/config-at-base ctx base [:format/formatters] Declaration))
        status       (get declared :status)
        formatters   (get-in declared [:config :format/formatters])
        changed      (when (seq formatters) (declaration/changed-paths ctx base))
        sorted       (some->> changed (path-check/in-place ctx))
        paths        (get sorted :in-place)
        errors       (when paths
                       (into (into [] (keep (partial formatter-error ctx paths)) formatters)
                             (path-check/refused-entries {:hard-linked [:format-hard-linked :format/hard-linked]
                                                          :misnamed    [:format-misnamed :format/misnamed]}
                                                         formatters sorted)))
        left-out     (path-check/left-out-entry :format-left-out :format/left-out formatters changed
                                                (path-check/accounted sorted))
        path         {:path declaration/config-path}]
    (cond
      (not inspectable?)     (skipped :format/no-worktree)
      (nil? base)            (skipped :format/no-base)
      (= :unlisted status)   (skipped :format/no-listing)
      (= :unreadable status) (from-failed-read (denied :format-declaration :format/unreadable path))
      (= :invalid status)    (denied :format-declaration :format/invalid
                                     (assoc path :errors (pr-str (get declared :errors))))
      (empty? formatters)    {:passed? true}
      (nil? paths)           (from-failed-read (denied :format-unlisted-changes :format/no-changes {}))
      (seq errors)           (with-warning {:passed? false :errors errors} left-out)
      :else                  (with-warning {:passed? true} left-out))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (check-format {:code/base-refs ["HEAD"]} {:execution/worktree-path "."})
  :leave-this-here)
