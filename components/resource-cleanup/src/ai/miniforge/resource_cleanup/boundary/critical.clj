;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.resource-cleanup.boundary.critical
  "Preserve fatal and interruption causes across owned-resource boundaries."
  (:require [ai.miniforge.resource-cleanup.boundary.throwable-graph :as graph]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} find-cause [predicate throwable]
  (loop [current throwable seen #{}]
    (cond
      (nil? current) nil
      (contains? seen current) nil
      (predicate current) current
      :else (recur (.getCause ^Throwable current) (conj seen current)))))

(defn- ^{:stratum 0} critical? [failure]
  (or (instance? Error failure) (instance? InterruptedException failure)))

(def ^{:private true :stratum 0} channel-interrupts
  "What an interrupted file operation throws, by name: Babashka has neither class."
  #{"java.nio.channels.ClosedByInterruptException" "java.nio.channels.FileLockInterruptionException"})

(defn ^{:stratum 0} propagate! [throwable]
  (when (instance? InterruptedException throwable) (.interrupt (Thread/currentThread)))
  (throw throwable))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} cause [throwable] (find-cause critical? throwable))

(defn- ^{:stratum 1} stops-work? [failure]
  (or (and (critical? failure) (not (instance? AssertionError failure)))
      (contains? channel-interrupts (.getName (class failure)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} propagate-stop! [throwable]
  (when-let [stop (graph/find-in stops-work? throwable)] (propagate! stop)))

(comment (cause nil))
