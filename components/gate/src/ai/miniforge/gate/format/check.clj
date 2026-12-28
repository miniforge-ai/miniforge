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
   touched. A repository that declares no formatter passes,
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
            [ai.miniforge.gate.messages :as messages]
            [clojure.string :as str]))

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

(def ^{:stratum 0} replacement-char
  "What decoding puts where a path's bytes are not UTF-8. A path holding
   it may name another file than the one git listed."
  "\uFFFD")

(def ^{:stratum 0} in-place-files-script
  "A POSIX sh script printing each of its arguments, paths relative to the
   working directory, that names a regular file with one link at that very
   path under the directory: not itself a symbolic link, resolved by
   `realpath` (links followed) to itself, and seen by `find` with a link
   count of 1. A link, a path through a linked directory, a hard-linked
   file, a directory, a submodule or a vanished path is left out, so a
   formatter that rewrites in place writes only the changed file it was
   given. Each printed path ends in a NUL. Once a path is a regular file,
   `realpath` and `find` have no reason to fail on it, so either failing
   ends the script nonzero, never with a list silently cut short. `./`
   keeps a name that starts with `-` from being read as an option; the `x`
   sentinel keeps a resolved name's trailing line breaks."
  (str "root=$(realpath .) || exit 1; "
       "for p; do [ -f \"./$p\" ] && [ ! -L \"./$p\" ] || continue; "
       "f=$(realpath \"./$p\" && printf x) || exit 2; f=${f%?x}; [ \"$f\" = \"$root/$p\" ] || continue; "
       "m=$(find \"./$p\" -links 1) || exit 2; [ -z \"$m\" ] || printf '%s\\000' \"$p\"; done; exit 0"))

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

(defn- ^{:stratum 0} from-failed-read
  "DENIAL with its errors marked :check/from-failed-read: a read that
   failed or did not finish made them."
  [denial]
  (update denial :errors (partial mapv #(assoc % :check/from-failed-read true))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Declaration
  "The config key the :format gate reads."
  [:map [:format/formatters {:optional true} [:vector Formatter]]])

(defn- ^{:stratum 1} in-place-paths
  "The PATHS a formatter may rewrite in place (`in-place-files-script`),
   checked where the checkout is, or nil when the check cannot run. A path
   holding `replacement-char`, or one the script was handed changed (an
   argument encoding other than UTF-8 can do that), is left out: the file
   it names may not be the one git listed."
  [ctx paths]
  (let [named (into [] (remove #(str/includes? % replacement-char)) paths)]
    (when-let [out (git-change/run ctx (into ["sh" "-c" in-place-files-script "sh"] named))]
      (into [] (comp (remove empty?) (filter (set named))) (str/split out #"\u0000")))))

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
        paths        (when (seq formatters)
                       (some->> (declaration/changed-paths ctx base) (in-place-paths ctx)))
        errors       (when paths (into [] (keep (partial formatter-error ctx paths)) formatters))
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
      (seq errors)           {:passed? false :errors errors}
      :else                  {:passed? true})))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (check-format {:code/base-refs ["HEAD"]} {:execution/worktree-path "."})
  :leave-this-here)
