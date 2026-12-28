;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.resource-cleanup.boundary.throwable-graph
  "Search a failure's causes and suppressed failures, by identity: either can
   lead back to it.")

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} children [failure]
  (cons (.getCause ^Throwable failure) (.getSuppressed ^Throwable failure)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} find-in
  "The first failure for which `predicate` holds: `root`, or one that it
   reaches, else nil."
  [predicate root]
  (loop [pending (list root) seen []]
    (let [current (first pending)]
      (cond
        (empty? pending) nil
        (or (nil? current) (some #(identical? current %) seen))
        (recur (rest pending) seen)
        (predicate current) current
        :else (recur (concat (children current) (rest pending)) (conj seen current))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} reaches? [root target]
  (some? (find-in #(identical? % target) root)))

(comment ::suppression-safety)
