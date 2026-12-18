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

(defn- ^{:stratum 0} lock-current? [dir id expected]
  (and expected (= expected (path/file-identity (path/admission-lock dir id) false))))

(defn- ^{:stratum 0} grant-root-current? [{:store/keys [directory backend]}]
  (when-let [expected (and directory (:store/lock-root backend))]
    (let [file (path/admission-lock directory ".authority")]
      (and (path/safe? file)
           (= expected (path/file-identity (.getParentFile ^java.io.File file) true))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} owner-current? [store id backend]
  (and (uuid? id) (admission-store/current? store)
       (lock-current? (:store/directory store) id (:store/lock-file backend))))

(defn ^{:stratum 1} with-current! [store run!]
  (if (admission-store/current? store)
    (let [result (run! (:store/directory store))]
      (if (admission-store/current? store) result (failure)))
    (failure)))

(defn ^{:stratum 1} with-controls! [store run!]
  (if (admission-store/controls-current? store)
    (let [result (run!)]
      (if (admission-store/controls-current? store) result (failure)))
    (failure)))

(defn ^{:stratum 1} with-grant-root!
  "Confirm the physical grant directory without reading model spend data."
  [store run!]
  (if (grant-root-current? store)
    (let [result (run! (:store/directory store))]
      (if (grant-root-current? store) result (failure)))
    (failure)))

(defn ^{:stratum 1} with-admission! [store ids run!]
  (let [dir (:store/directory store)
        keep! (fn [next! id]
                (fn [held]
                  (lock/call! dir id true true false #(next! (assoc held id %)))))
        check! (fn [held]
                 (let [current? #(and (grant-root-current? store)
                                      (every? (fn [[id key]] (lock-current? dir id key)) held))]
                   (if (current?)
                     (let [result (run! current?)]
                       (if (current?) result (failure)))
                     (failure))))]
    (cond
      (not (and (seq ids) (every? uuid? ids)))
      (anomaly/anomaly :invalid-input (msg/t :store/read-failed) {})
      (grant-root-current? store) ((reduce keep! check! (reverse (sort-by str (distinct ids)))) {})
      :else (failure))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-owner! [store effect-id create? run!]
  (cond
    (not (uuid? effect-id)) (anomaly/anomaly :invalid-input (msg/t :store/read-failed) {})
    (admission-store/current? store)
    (lock/call! (:store/directory store) effect-id create? true
                (fn [lock-id]
                  (let [backend (assoc (admission-store/dispatch-backend store) :store/lock-file lock-id)]
                    (if (and lock-id (owner-current? store effect-id backend))
                      (run! backend)
                      (failure)))))
    :else (failure)))

(comment (with-owner! nil nil false identity))
