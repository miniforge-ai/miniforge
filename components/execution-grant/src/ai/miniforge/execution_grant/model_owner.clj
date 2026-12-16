;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.model-owner
  "Hold a hosted model effect's lock on its verified authority storage."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.admission-store :as admission-store]
            [ai.miniforge.execution-grant.messages :as msg]
            [ai.miniforge.execution-grant.store-lock :as lock]
            [ai.miniforge.execution-grant.store-path :as path]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} failure []
  (anomaly/anomaly :unavailable (msg/t :store/read-failed) {}))

(defn ^{:stratum 0} owner-current? [store id backend]
  (and (admission-store/current? store)
       (= (:store/lock-file backend)
          (path/file-identity (path/admission-lock (:store/directory store) id) false))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} with-current! [store run!]
  (if (admission-store/current? store)
    (let [result (run! (:store/directory store))]
      (if (admission-store/current? store) result (failure)))
    (failure)))

(defn ^{:stratum 1} with-owner! [store effect-id create? run!]
  (if (admission-store/current? store)
    (lock/call! (:store/directory store) effect-id create? create?
                (fn [lock-id]
                  (let [backend (assoc (admission-store/dispatch-backend store) :store/lock-file lock-id)]
                    (if (and lock-id (owner-current? store effect-id backend))
                      (run! backend)
                      (failure)))))
    (failure)))

(comment (with-owner! nil nil false identity))
