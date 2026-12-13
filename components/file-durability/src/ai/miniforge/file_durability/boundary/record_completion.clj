;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-completion
  "Accept a bounded reply only with its matching exit and clean stdout EOF."
  (:require [ai.miniforge.file-durability.boundary.probe-deadline :as deadline]
            [ai.miniforge.file-durability.boundary.record-frames :as frames]
            [ai.miniforge.file-durability.boundary.record-protocol :as protocol])
  (:import [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} completed? [until ^Process child value]
  (let [expected-exit (if (= :refused (:record/status value)) protocol/refused-exit 0)]
    (and (.waitFor child (deadline/remaining-ms until) TimeUnit/MILLISECONDS)
         (= expected-exit (.exitValue child))
         (= -1 (.read (.getInputStream child)))
         (deadline/live? until))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} receive! [until ^Process child budget]
  (let [value (frames/response! (.getInputStream child) (:record/limit-bytes budget))]
    (when (and value (completed? until child value)) value)))

(comment (deadline/live? (System/nanoTime)))
