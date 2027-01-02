;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-boundary
  "Convert filesystem and codec failures at the artifact publication boundary."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.messages :as msg]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} failure [type key id]
  (anomaly/anomaly type (msg/t key) {:artifact/id id}))

(defn ^{:stratum 0} safe-path-with-exception-handling [predicate directory]
  (try+ (boolean (predicate directory))
        (catch IllegalArgumentException _
          (cleanup/propagate-if-requested! (:throwable &throw-context)) false)
        (catch java.io.IOException _
          (cleanup/propagate-if-requested! (:throwable &throw-context)) false)))

(defn ^{:stratum 0} retain-cleanup-failure
  "One anomaly for an operation that gave `result` and whose cleanup gave
   the anomaly `cleanup`: `result` with the cleanup's failure in its data
   when it is an anomaly too, else `cleanup` with `result` as `key`."
  [key result cleanup]
  (if (anomaly/anomaly? result)
    (assoc-in result [:anomaly/data :publication/cleanup-failure] cleanup)
    (assoc-in cleanup [:anomaly/data key] result)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} call-with-exception-handling
  ([id operation] (call-with-exception-handling id :unavailable :publication/unconfirmed operation))
  ([id type key operation]
   (try+ (operation)
         (catch Object _
           (let [thrown (:throwable &throw-context)]
             (cleanup/propagate-if-requested! thrown)
             (let [result (if (instance? Error thrown)
                            (failure :fatal :publication/fatal id)
                            (failure type key id))]
               (when (instance? InterruptedException thrown) (.interrupt (Thread/currentThread)))
               result))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} store-with-cleanup [id store release!]
  (let [result (try+ (call-with-exception-handling id store)
                     (catch Object _ (cleanup/after-failure! (:throwable &throw-context) release!)))
        cleaned (call-with-exception-handling id :unavailable :publication/cleanup-failed release!)]
    (if (anomaly/anomaly? cleaned)
      (retain-cleanup-failure :publication/stored result cleaned)
      result)))
