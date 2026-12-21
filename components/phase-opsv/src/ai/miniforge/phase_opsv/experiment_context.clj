;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.experiment-context
  "One host-owned publication point per experiment. Neither port is request data.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} create [initial]
  (let [context (atom initial)]
    {:current-context (fn
                        ([] @context)
                        ([handoff!] (locking context (handoff! @context))))
     :update-context! (fn [change & args]
                        (locking context (apply swap! context change args)))}))

(comment ::observe-the-response-outside-the-handoff)
