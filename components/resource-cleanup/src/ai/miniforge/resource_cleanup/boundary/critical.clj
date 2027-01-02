;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.resource-cleanup.boundary.critical
  "Preserve fatal and interruption causes across owned-resource boundaries.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} on-failure! [operation handle!]
  ;; Catch by class before any cause traversal. A Java cause graph can cycle.
  (try (operation)
       (catch Throwable failure (handle! failure))))

(defn ^{:stratum 0} find-cause [predicate throwable]
  (loop [current throwable seen #{}]
    (cond
      (nil? current) nil
      (contains? seen current) nil
      (predicate current) current
      :else (recur (.getCause ^Throwable current) (conj seen current)))))

(defn- ^{:stratum 0} critical? [failure]
  (or (instance? Error failure) (instance? InterruptedException failure)))

(defn- ^{:stratum 0} interruption? [failure]
  ;; FileChannel closes on interruption. Babashka cannot import this class.
  (or (instance? InterruptedException failure)
      (= "java.nio.channels.ClosedByInterruptException" (some-> failure class .getName))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} propagate! [throwable]
  (when (interruption? throwable) (.interrupt (Thread/currentThread)))
  (throw throwable))

(defn ^{:stratum 1} cause [throwable] (find-cause critical? throwable))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} propagate-critical! [throwable]
  (when-let [failure (or (find-cause #(instance? Error %) throwable)
                         (find-cause interruption? throwable))]
    (propagate! failure)))

(comment (cause nil))
