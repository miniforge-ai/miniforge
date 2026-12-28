;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.boundary.full-stop-request
  "Authorize once for immediate containment. Keep audit retry independent."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.boundary.full-stop :as authority]
            [ai.miniforge.control-plane.boundary.full-stop-audit :as audit]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} record-authorized! [current-stream! verified]
  (let [record! (partial audit/record! current-stream! (atom nil) (:authorization/evidence verified))
        result (record!)]
    (cond-> (assoc verified :audit/request result)
      (= :failed (:audit/status result)) (assoc :audit/retry! record!))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} record! [host current-stream! action]
  (anomaly/let-ok [verified (authority/authorize! host action)]
    (record-authorized! current-stream! verified)))

(comment ::trusted-controller-only)
