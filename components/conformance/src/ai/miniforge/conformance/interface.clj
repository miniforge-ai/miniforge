;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.conformance.interface
  "API surface class 1 (in-process: protocols and EDN values). How a
   port's conformance fixture runs its checks and reports them.

   A result is `{:check/id :check/outcome :check/detail}`. Only
   `:check/passed` counts. A check that could not run is `:check/unrun`,
   never passed. Results become evidence, so a check puts no secret in its
   detail, and a throw is recorded by its class alone: an exception's text
   may quote one."
  (:require
   [ai.miniforge.conformance.core :as core]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} run
  "Run `checks`, `[id check]` pairs in order, each on a fresh target from
   `make-target`. A check takes the target and returns `[passed? detail]`,
   or nil when the target lacks what it needs. One that throws, in making
   its target or after, is failed, and the rest still run. An interrupt,
   thrown or left on the thread, or an Error that is no failed assertion
   ends the run: it is thrown."
  [checks make-target]
  (core/run checks make-target))

(defn ^{:stratum 0} at-once
  "Call each of `fs`, functions of no arguments, on a thread of its own,
   all let go at once when every thread has started. Their results in
   order. The `timeout-ms` limit starts just before they are let go: one
   that has not returned by its end gives nil, even if it returns before it
   is collected, and one still running is interrupted. One that
   throws makes this throw, wrapped in an `ExecutionException`, once the
   callers before it have answered. For a check that races callers."
  [fs timeout-ms]
  (core/at-once fs timeout-ms))

(comment
  (run [[:check/example (constantly [true {}])]] (constantly {})))
