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
   its target or after, is failed, and the rest still run."
  [checks make-target]
  (core/run checks make-target))

(comment
  (run [[:check/example (constantly [true {}])]] (constantly {})))
