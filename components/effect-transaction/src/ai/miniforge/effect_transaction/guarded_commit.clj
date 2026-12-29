;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.effect-transaction.guarded-commit
  "Place the effect claim inside the host admission, then run the effect."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.commit :as commit]
            [ai.miniforge.effect-transaction.envelope-signature :as envelope]
            [ai.miniforge.effect-transaction.messages :as msg]
            [ai.miniforge.effect-transaction.record :as record]
            [ai.miniforge.effect-transaction.store :as store]
            [ai.miniforge.execution-grant.interface :as grant])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} denied [t]
  (anomaly/anomaly :unauthorized (msg/t :grant/recheck-failed {:outcome "ungranted"})
                   (record/lifecycle-position t)))

(defn- ^{:stratum 0} eligible? [t current at]
  (and (= [(:effect/grant-id t) (:effect/class t)] ((juxt :grant/id :grant/effect-class) current))
       (grant/authorized? (grant/authorize current {:effect/scope (assoc (:effect/proposal t) :effect/id (:effect/id t))
                                                    :usage/count 1} at))))

(defn- ^{:stratum 0} claim-once! [owner live? slot claim! current permit!]
  (when (and (identical? owner (Thread/currentThread)) @live? (compare-and-set! slot nil ::attempted))
    (let [result (claim! current permit!)]
      (reset! slot result)
      result)))

(defn- ^{:stratum 0} publish-claim! [dir t now deadline backend current?]
  (let [changes (cond-> {:effect/state :committing :effect/authority :granted}
                  backend (assoc :effect/dispatch-backend backend))
        written (record/advance! dir t changes now)
        confirmed? (and (not (anomaly/anomaly? written))
                        (= written (store/confirm-exact! dir written)))
        current? (if (current?) current? (constantly false))
        uncertain? (#{:fault :unavailable :timeout} (:anomaly/type written))]
    (cond
      uncertain? {:claim/record (record/next-record t changes now)
                  :claim/proposal t :claim/write-failure written :claim/current? current?}
      (anomaly/anomaly? written) written
      :else {:claim/record written :claim/deadline deadline
             :claim/confirmed? confirmed?
             :claim/current? current?})))

(defn- ^{:stratum 0} unknown [record]
  {:effect/id (:effect/id record) :effect/state :unknown-outcome})

(defn- ^{:stratum 0} ->instant [value]
  (if (instance? Instant value) value (Instant/ofEpochMilli (inst-ms value))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} claim! [dir t clock current permit!]
  (anomaly/let-ok [signed? (grant/check-signature current)
                   bound? (envelope/check-binding t)]
    (if (and signed? bound? (eligible? t current (clock)))
      (anomaly/let-ok [allowed (permit!)]
        (let [permit-deadline (:admission/expires-at allowed)
              grant-deadline (->instant (:grant/expires-at current))
              backend (:admission/backend allowed)
              current? (get allowed :admission/current? (constantly true))
              same-store? (current?)
              now (clock)]
          (if (and same-store? (.isAfter ^Instant grant-deadline ^Instant now)
                   (or (not (:effect/owner-store-id t)) backend)
                   (or (true? allowed)
                       (and (instance? Instant permit-deadline) (.isAfter ^Instant permit-deadline ^Instant now)))
                   (eligible? t current now))
            (let [deadline (if permit-deadline (first (sort [permit-deadline grant-deadline])) grant-deadline)]
              (publish-claim! dir t now deadline backend current?))
            (denied t))))
      (denied t))))

(defn- ^{:stratum 1} deliver! [dir claimed clock effect-fn admitted]
  (let [{:claim/keys [record deadline current? confirmed? proposal write-failure]} claimed
        refused? (or (not confirmed?) (not (identical? claimed admitted)))
        interrupted? (when refused? (or (Thread/interrupted) (instance? InterruptedException admitted)))]
    (try
      (let [stored (when (current?) (store/read-record dir (:effect/id record)))]
        (cond
          (and (= record stored) (current?))
          (let [now (clock)]
            (cond
              refused? (commit/unsent! dir record now "admission-failed-before-dispatch" current?)
              (.isAfter ^Instant deadline ^Instant now) (commit/settle-guarded! dir record effect-fn current?)
              :else (commit/unsent! dir record now "expired-before-dispatch" current?)))

          (and write-failure (= proposal stored) (current?)) write-failure
          :else (unknown record)))
      (finally
        (when interrupted? (.interrupt (Thread/currentThread)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} commit! [dir expected clock admit! effect-fn owner]
  (anomaly/let-ok [t (commit/read-proposed dir (:effect/id expected) (:effect/owner-store-id expected) owner)]
    (if (= expected t)
      (let [slot (atom nil)
            live? (volatile! true)
            claim (partial claim-once! (Thread/currentThread) live? slot (partial claim! dir t clock))
            admitted (try
                       (admit! claim)
                       (catch Exception failure
                         (if (:claim/record @slot) failure (throw failure)))
                       (finally (vreset! live? false)))
            claimed @slot]
        (cond
          (:claim/record claimed)
          (deliver! dir claimed clock effect-fn admitted)
          (anomaly/anomaly? claimed) claimed
          (anomaly/anomaly? admitted) admitted
          :else (denied t)))
      (record/wrong-state (msg/t :commit/not-proposed) (record/lifecycle-position t)))))

(comment (commit! nil nil nil nil nil nil))
