;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.execution-grant.run-dispatch
  "A verified caller must still check live grant, policy and revocation
   during preparation, before the coordinator claims the handoff. Durable ownership is necessary, not sufficient."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.run-record :as storage]
            [ai.miniforge.execution-grant.run-record-config :as settings]
            [ai.miniforge.execution-grant.run-schema :as schema]
            [ai.miniforge.file-durability.interface :as durability]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} prepare-current! [{:workflow/keys [id identity-digest] :as owner} prepare! reply]
  (anomaly/let-ok [record (storage/decode id reply)]
    (cond
      (not= identity-digest (:workflow/identity-digest record))
      (storage/failure id :unauthorized :run/identity-mismatch)

      (not= :active (:authority/state record))
      (storage/failure id :unauthorized :run/stopped)

      (not= (dissoc owner :workflow/id :workflow/identity-digest) (:authority/attempt record))
      (storage/failure id :conflict :run/attempt-mismatch)

      :else (prepare!))))

(def ^{:stratum 0} Arguments
  [:tuple :any (conj schema/Attempt [:workflow/id :uuid] [:workflow/identity-digest schema/IdentityDigest])
   durability/LaunchStopFlag fn? durability/LaunchRecordCount])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} invoke! [root owner stopped? prepare! record-count]
  (let [budget (cond-> settings/budget (> record-count 1) (assoc :launch/record-count record-count))]
    (durability/with-current-record! root (str (:workflow/id owner)) budget stopped?
      (partial prepare-current! owner prepare!))))

(comment ::never-wait-for-the-provider-under-the-publication-lock)
