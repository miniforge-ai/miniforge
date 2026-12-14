;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.conformance.core
  "Running a fixture's checks, one result each.")

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} result
  [id outcome detail]
  {:check/id id :check/outcome outcome :check/detail detail})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} checked
  "Check `id`, run by `check`: its result. A broken `assert` or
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
  [checks make-target]
  (mapv (fn [[id check]] (checked id #(check (make-target)))) checks))
