;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.spec-drift
  "Distinguish a changed spec from an unauthenticated checkpoint. Never return restore data."
  (:require [ai.miniforge.workflow-identity.admission :as admission]
            [ai.miniforge.workflow-identity.generation :as generation]
            [ai.miniforge.workflow-identity.seal :as seal]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} compare-file [original actual read! selection]
  (let [{:keys [manifest files] :as stored} (read! selection)
        path (:workflow/spec-path manifest)
        data (get files path)]
    (when (and (map? files) (bytes? data))
      (vreset! actual (seal/digest (aclone ^bytes data)))
      ;; Only for authenticating the manifest and the other files. The caller
      ;; cannot obtain these bytes or use the comparison to authorize restore.
      (assoc-in stored [:files path] original))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} inspect [controller id read!]
  (when-let [run (and (uuid? id) (fn? read!) (admission/load-admission controller id))]
    (let [original (get-in run [:snapshots :workflow/spec])
          actual (volatile! nil)
          compare! (partial compare-file original actual read!)
          {:keys [manifest selection]} (generation/load-current controller id compare!)
          expected (:workflow/spec-hash manifest)]
      (when (and selection @actual (not= expected @actual)
                 (= expected (get-in run [:identity :identity/claims :workflow/spec-digest])))
        {:selection selection :workflow/status (:workflow/status manifest)
         :expected-hash expected :actual-hash @actual}))))

(comment ::diagnostic-only)
