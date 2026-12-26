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
   repository that declares no formatter passes, untouched. A formatter
   that exits nonzero or does not finish denies with its output, as does
   a declaration that does not read or does not match its schema. With
   no worktree or executor to run in, or no base commit to read the
   declaration from, the check is skipped with a warning."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.lint.command :as command]
            [ai.miniforge.gate.lint.declaration :as declaration]
            [ai.miniforge.gate.lint.finding :as finding]
            [ai.miniforge.gate.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Declaration
  "The config key the :format gate reads. A formatter has the shape of a
   `:lint/linters` entry, and its `:command` may rewrite the files it is
   given."
  [:map [:format/formatters {:optional true} [:vector declaration/Linter]]])

(def ^{:stratum 0} formatter-kind
  "How a formatter's failed run reads (see `finding/lint-kind`)."
  {:type     :format-failed
   :messages {:exited      :format/failed
              :overflowed  :format/failed
              :timed-out   :format/timed-out
              :interrupted :format/interrupted
              :not-started :format/not-started}})

(defn- ^{:stratum 0} skipped
  "A pass carrying one warning: the check could not run."
  [message-key]
  {:passed?  true
   :warnings [{:type    :format-skipped
               :message (messages/t message-key)}]})

(defn- ^{:stratum 0} denied
  "A denial carrying one error of ERROR-TYPE, its message MESSAGE-KEY
   filled with PARAMS."
  [error-type message-key params]
  {:passed? false
   :errors  [{:type    error-type
              :message (messages/t message-key params)}]})

;------------------------------------------------------------------------------ Layer 1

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
        paths        (when (seq formatters) (declaration/changed-paths ctx base))
        errors       (when paths (into [] (keep (partial formatter-error ctx paths)) formatters))
        path         {:path declaration/config-path}]
    (cond
      (not inspectable?)     (skipped :format/no-worktree)
      (nil? base)            (skipped :format/no-base)
      (= :unlisted status)   (skipped :format/no-listing)
      (= :unreadable status) (denied :format-declaration :format/unreadable path)
      (= :invalid status)    (denied :format-declaration :format/invalid
                                     (assoc path :errors (pr-str (get declared :errors))))
      (empty? formatters)    {:passed? true}
      (nil? paths)           (denied :format-unlisted-changes :format/no-changes {})
      (seq errors)           {:passed? false :errors errors}
      :else                  {:passed? true})))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (check-format {:code/base-refs ["HEAD"]} {:execution/worktree-path "."})
  :leave-this-here)
