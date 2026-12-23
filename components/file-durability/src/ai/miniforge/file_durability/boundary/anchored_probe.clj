;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.anchored-probe
  "Own one descriptor-bound disposable proof, including bounded native cleanup."
  (:require [ai.miniforge.file-durability.boundary.anchored-probe-process :as process]
            [ai.miniforge.file-durability.boundary.anchored-probe-packet :as packet]
            [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.boundary.descriptor-receipt :as receipt]
            [ai.miniforge.file-durability.boundary.probe-deadline :as deadline]
            [ai.miniforge.resource-cleanup.interface :as cleanup]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} prove! [path expected until child]
  (let [observed (receipt/receive! until child)]
    (if (and (= expected observed) (deadline/live? until))
      (do (process/permit! child)
          (process/outcome path until child))
      false)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} call! [path expected request budget]
  (let [result (volatile! nil)
        until (deadline/after-ms (:probe/timeout-ms budget))
        child (process/start! path expected request)
        operation (comp (partial vreset! result) (partial prove! path expected until child))]
    (cleanup/finish! operation (partial descriptor/release! path (:probe/exit-timeout-ms budget) child))
    @result))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check! [path expected peer lock-limits budget]
  (call! path expected (packet/text expected peer lock-limits) budget))

(defn ^{:stratum 2} qualify! [profile path expected peer lock-limits budget]
  (call! path expected (packet/qualification-text profile expected peer lock-limits) budget))

(comment (deadline/live? (System/nanoTime)))
