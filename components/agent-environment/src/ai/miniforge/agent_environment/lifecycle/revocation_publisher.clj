;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent-environment.lifecycle.revocation-publisher
  "Commit a provision grant revocation, then notify the owning controller."
  (:require
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.ledger :as ledger]
   [ai.miniforge.agent-environment.lifecycle.revocation :as revocation]
   [ai.miniforge.agent-environment.lifecycle.support :as support]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} concerns-grant? [id entry]
  (and (= id (:entry/grant-id entry)) (not= :state/released (:entry/state entry))))

(defn- ^{:stratum 0} enforce-entry! [c acting id entry]
  (let [lease (lease/current-lease entry)
        state (:entry/state entry)
        stopped (when (contains? (get lease/admitted-states :environment/cancel) state)
                  (revocation/enforce! c acting id lease))]
    {:revocation/target (lease/request-key (:entry/request entry))
     :revocation/generation (:entry/generation entry)
     :revocation/stop (or stopped {:call/outcome :outcome/uncertain})}))

(defn- ^{:stratum 0} reported [grant results]
  (let [failed? (anomaly/anomaly? results)
        stopped? (and (not failed?)
                      (every? #(= :outcome/applied (get-in % [:revocation/stop :call/outcome])) results))]
    (cond-> {:revocation/grant-id (:grant/id grant)
             :revocation/revoked-at (:grant/revoked-at grant)
             :revocation/reason (:grant/revocation-reason grant)
             :revocation/outcome (if stopped? :outcome/applied :outcome/uncertain)}
      failed? (assoc :revocation/ledger-anomaly results)
      (not failed?) (assoc :revocation/targets results))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} notify! [c acting grant]
  (let [entries (ledger/all-entries (:controller/ledger c))
        id (:grant/id grant)]
    (reported grant
              (if (anomaly/anomaly? entries)
                entries
                (into [] (comp (filter (partial concerns-grant? id))
                               (map (partial enforce-entry! c acting id))) entries)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} publish! [c acting id]
  (if-let [revoke! (:controller/revoke-grant! c)]
    (support/uninterruptible
     #(anomaly/let-ok [_ (revocation/owned-grant! c acting id)
                       committed (revoke! id :revocation/operator (support/now c))]
        (notify! c acting committed)))
    (refusal/reason-anomaly :anomalies.agent-environment/revocation-publisher-unavailable {})))

(comment (publish! nil nil nil))
