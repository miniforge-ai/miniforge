;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.anchored-probe
  "Own one descriptor-bound disposable proof, including bounded native cleanup."
  (:require [ai.miniforge.file-durability.boundary.anchored-probe-process :as process]
            [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.boundary.descriptor-receipt :as receipt]
            [ai.miniforge.file-durability.boundary.probe-deadline :as deadline]
            [ai.miniforge.resource-cleanup.interface :as cleanup])
  (:import [java.lang Process]
           [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} exited-successfully? [until ^Process child]
  (and (.waitFor child (deadline/remaining-ms until) TimeUnit/MILLISECONDS)
       (zero? (.exitValue child))
       (deadline/live? until)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} prove! [expected until child]
  (let [observed (receipt/receive! until child)]
    (boolean
     (when (and (= expected observed) (deadline/live? until))
       (process/permit! child)
       (exited-successfully? until child)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check! [path expected peer lock-limits budget]
  (let [result (volatile! nil)
        until (deadline/after-ms (:probe/timeout-ms budget))
        child (process/start! path expected peer lock-limits)
        operation (comp (partial vreset! result) (partial prove! expected until child))]
    (cleanup/finish! operation (partial descriptor/release! path (:probe/exit-timeout-ms budget) child))
    @result))

(comment (deadline/live? (System/nanoTime)))
