;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.resource-cleanup.boundary.operations
  "Run owned cleanup without masking primary, fatal or structured failures,
   and run a call with a pending interrupt held off (`holding-interrupt`)."
  (:require [ai.miniforge.resource-cleanup.boundary.critical :as critical]
            [ai.miniforge.resource-cleanup.boundary.throwable-graph :as graph]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} preferred [primary cleanup]
  ;; A fatal close must not be suppressed underneath an interrupted operation.
  (let [fatal? #(instance? Error %)]
    (or (critical/find-cause fatal? primary)
        (critical/find-cause fatal? cleanup)
        (critical/cause primary) (critical/cause cleanup)
        primary cleanup)))

(defn- ^{:stratum 0} suppress! [failure other]
  (when (and other (not (graph/reaches? other failure)))
    (.addSuppressed ^Throwable failure other)))

(defn ^{:stratum 0} holding-interrupt [f]
  (let [interrupted? (Thread/interrupted)]
    (try (f)
         (finally
           (when interrupted? (.interrupt (Thread/currentThread)))))))

(defn- ^{:stratum 0} capture [operation]
  (critical/on-failure! (fn [] (operation) nil) identity))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} propagate! [primary cleanup]
  (when-let [failure (preferred primary cleanup)]
    (suppress! failure primary)
    (suppress! failure cleanup)
    (critical/propagate! failure)))

(defn- ^{:stratum 1} capture-cleanup [cleanup]
  (holding-interrupt (partial capture cleanup)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} after-failure! [failure cleanup]
  (propagate! failure (capture-cleanup cleanup)))

(defn ^{:stratum 2} finish! [operation cleanup]
  (let [primary (capture operation)
        secondary (capture-cleanup cleanup)]
    (propagate! primary secondary)))

(comment ::cleanup-failure-priority)
