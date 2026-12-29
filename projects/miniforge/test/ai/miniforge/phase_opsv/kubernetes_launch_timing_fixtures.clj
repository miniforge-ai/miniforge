;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-launch-timing-fixtures
  (:require [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.phase-opsv.boundary.kubernetes-grant-window :as window])
  (:import [java.time Duration]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} read-and-advance! [current! reads elapsed now directory id]
  (let [stored (current! directory id)]
    (when (= 2 (swap! reads inc))
      (reset! elapsed (.toNanos (Duration/between now (:grant/expires-at stored)))))
    stored))

(defn- ^{:stratum 0} trace-current! [current! trace directory id]
  (let [stored (current! directory id)]
    (swap! trace conj [:read (:grant/revoked-at stored)])
    stored))

(defn- ^{:stratum 0} revoke-on-clock! [trace {:keys [clock authority-directory]} id]
  (let [now (clock)
        revoked (grant/revoke-stored! authority-directory id :revocation/operator now)]
    (swap! trace conj [:revoke (:grant/revoked-at revoked)])
    now))

(defn- ^{:stratum 0} read-and-publish! [current! reads publish! directory id]
  (let [stored (current! directory id)]
    (when (= 2 (swap! reads inc)) (publish!))
    stored))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} publishing-admission! [call! reads publish! & args]
  (with-redefs [grant/current (partial read-and-publish! grant/current reads publish!)]
    (apply call! args)))

(defn ^{:stratum 1} revoking-admission! [call! trace current-context! runtime issued & args]
  (let [clock (partial revoke-on-clock! trace runtime (:grant/id issued))]
    (with-redefs [grant/current (partial trace-current! grant/current trace)]
      (apply call! current-context! (assoc runtime :clock clock) issued args))))

(defn ^{:stratum 1} delayed-admission! [call! reads elapsed now & args]
  (with-redefs [grant/current (partial read-and-advance! grant/current reads elapsed now)
                window/monotonic-nanos (partial deref elapsed)]
    (apply call! args)))

(comment ::advance-elapsed-time-only-on-the-second-read)
