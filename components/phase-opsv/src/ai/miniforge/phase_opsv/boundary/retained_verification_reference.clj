;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.boundary.retained-verification-reference
  "Reload a protected verification reference only from its acknowledged workflow evidence."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.phase-opsv.messages :as msg]
            [ai.miniforge.phase-opsv.protected-material :as protected]
            [ai.miniforge.phase-opsv.retained-preparation :as retained]
            [ai.miniforge.phase-opsv.verification-artifact-reference :as reference]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} refused [category]
  (anomaly/anomaly category (msg/ts :verification/retained-lineage-required) {}))

(defn ^{:stratum 0} check-interruption! []
  (when (.isInterrupted (Thread/currentThread)) (throw (InterruptedException.))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read! [ctx assembly kind {id :artifact/id :as pinned}]
  (check-interruption!)
  (if (and (uuid? id) (retained/acknowledged? ctx assembly id))
    (let [value (artifact/read-published (get-in ctx [:execution/opts :opsv/artifact-directory]) id)]
      (check-interruption!)
      (cond
        (= :fatal (:anomaly/type value)) (refused :fatal)
        (or (nil? value) (anomaly/anomaly? value)) (refused :unavailable)
        (and (= pinned (reference/pin value))
             (= kind (reference/kind value))
             (protected/valid? ctx value)) value
        :else (refused :conflict)))
    (refused :conflict)))

(comment (read! {} {} :verification {}))
