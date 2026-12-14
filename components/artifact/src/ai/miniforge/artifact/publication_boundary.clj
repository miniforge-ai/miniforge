;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-boundary
  "Convert filesystem and codec failures at the artifact publication boundary."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} failure [type key id]
  (anomaly/anomaly type (msg/t key) {:artifact/id id}))

(defn ^{:stratum 0} safe-path-with-exception-handling [predicate directory]
  (try (boolean (predicate directory))
       (catch IllegalArgumentException _ false)
       (catch java.io.IOException _ false)))

(defn- ^{:stratum 0} publish-and-confirm! [publish confirm]
  (let [published (publish)]
    (if (anomaly/anomaly? published) published (confirm))))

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
   (try (operation)
        (catch InterruptedException _
          (let [result (failure type key id)] (.interrupt (Thread/currentThread)) result))
        (catch Error _ (failure :fatal :publication/fatal id))
        (catch Throwable _ (failure type key id)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} store-with-cleanup [id store cleanup]
  (let [result (call-with-exception-handling id store)
        cleaned (call-with-exception-handling id :unavailable :publication/cleanup-failed cleanup)]
    (if (anomaly/anomaly? cleaned)
      (retain-cleanup-failure :publication/stored result cleaned)
      result)))

(defn ^{:stratum 2} publish-with-cleanup [id publish confirm cleanup]
  (let [result (call-with-exception-handling id (partial publish-and-confirm! publish confirm))
        cleaned (call-with-exception-handling id :unavailable :publication/cleanup-failed cleanup)]
    (if (anomaly/anomaly? cleaned) (retain-cleanup-failure :publication/confirmed-artifact result cleaned) result)))
