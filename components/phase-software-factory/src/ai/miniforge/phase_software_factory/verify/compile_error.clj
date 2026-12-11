;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-software-factory.verify.compile-error
  "Read the compile errors a test run's output names, for the summary of a
   run that failed outside any test."
  (:require [ai.miniforge.phase-software-factory.verify.output-config :as config]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} cause-text
  "`cause` trimmed, or nil when blank. When `poly?`, less poly's trailing
   `{:form (do ...)}` map, which is not part of the cause."
  [poly? cause]
  (some-> cause
          (cond-> poly? (str/replace config/form-trailer-pattern ""))
          str/trim
          not-empty))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} line-compile-errors
  "Each compile error on `line` as [header cause], the cause nil when the
   line prints none. Only a line holding poly's exception
   (`config/poly-form-error-marker`) ends with poly's trailer; on any other
   line a `{:form ...}` ending is the cause's own."
  [line]
  (let [poly? (str/includes? line config/poly-form-error-marker)]
    (for [[_ header cause] (re-seq config/compile-error-pattern line)]
      [header (cause-text poly? cause)])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} listed
  "Each distinct compile error in `output`, once, with the cause printed
   beside it, at most `config/max-compile-errors`. A copy without a cause,
   as the compiler's own stack trace prints it, gives way to a copy of the
   same error with one."
  [output]
  (let [found (distinct (mapcat line-compile-errors (str/split-lines (str output))))
        caused (set (keep (fn [[header cause]] (when cause header)) found))]
    (into []
          (comp (remove (fn [[header cause]] (and (nil? cause) (caused header))))
                (map (fn [[header cause]] (str/join " " (remove nil? [header cause]))))
                (take config/max-compile-errors))
          found)))

(comment
  (listed "Syntax error compiling at (demo/a_test.clj:3:1).; No such var: demo/foo"))
