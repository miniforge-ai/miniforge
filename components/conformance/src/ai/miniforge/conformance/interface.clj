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
   may quote one.")

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} result
  [id outcome detail]
  {:check/id id :check/outcome outcome :check/detail detail})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} checked
  "Check `id`, run by `check`: see [[run]]. A broken `assert` or
   pre-condition throws an AssertionError, which is not an Exception."
  [id check]
  (let [thrown #(result id :check/failed {:thrown (.getName (class %))})]
    (try
      (if-let [[passed? detail] (check)]
        (result id (if passed? :check/passed :check/failed) detail)
        (result id :check/unrun {}))
      (catch Exception e (thrown e))
      (catch AssertionError e (thrown e)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run
  "Run `checks`, `[id check]` pairs in order, each on a fresh target from
   `make-target`. A check takes the target and returns `[passed? detail]`,
   or nil when the target lacks what it needs. One that throws, in making
   its target or after, is failed, and the rest still run."
  [checks make-target]
  (mapv (fn [[id check]] (checked id #(check (make-target)))) checks))

(comment
  (run [[:check/example (constantly [true {}])]] (constantly {})))
