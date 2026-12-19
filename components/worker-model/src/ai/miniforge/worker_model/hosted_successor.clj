;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.hosted-successor
  "Reserve a single immutable checkpoint successor per settled source placement."
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.agent-worker.interface :as worker]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.ledger-store.interface.protocol :as ledger]
            [ai.miniforge.tenancy.interface :as tenancy]
            [ai.miniforge.worker-model.checkpoint.acceptance-store :as accepted]
            [ai.miniforge.worker-model.hosted-placement :as placement]
            [ai.miniforge.worker-model.hosted-placement-index :as index]
            [ai.miniforge.worker-model.hosted-successor-record :as record]
            [ai.miniforge.worker-model.lease-authority :as leases]
            [ai.miniforge.worker-model.workload-credential :as credential]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} source! [placement-ledger id]
  (anomaly/let-ok [row (ledger/read-entry placement-ledger [placement/prefix id :intent])]
    (when (= 1 (:ledger/revision row))
      (let [source (index/read-placement placement-ledger (:ledger/entry row))]
        (when (and (= id (:placement/id source)) (= :settled (:placement/state source))
                   (= :failed (:placement/outcome source)) (empty? (:placement/unresolved source)))
          source)))))

(defn- ^{:stratum 0} resolve! [placement-ledger entry]
  (let [intent (:successor/intent entry)]
    (anomaly/let-ok [_ (index/ensure-intent! placement-ledger intent)]
      (assoc (index/read-placement placement-ledger intent)
             :placement/accepted-checkpoint (:successor/accepted entry)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} eligible! [{:keys [authority-ledger]} root-ledger environment id]
  (anomaly/let-ok [source (source! authority-ledger id)
                   checkpoint (when source (accepted/read! root-ledger (:placement/binding source)))
                   pinned (leases/environment-for {:environment environment :authority-ledger root-ledger}
                                                  {:credential/placement-id id})
                   deleted (when checkpoint (env/placement-deleted? pinned (:placement/acting source) (:placement/lease source)))]
    (if (and checkpoint (true? deleted)) [source checkpoint] (credential/denied))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} reserve! [{:keys [authority-ledger] :as options} root-ledger environment id acting request attempt config provision-id spend-id launch]
  (if (and (string? id) (m/validate tenancy/ActingContext acting) (m/validate env/Request request)
           (nil? (:environment/placement-id request)) (pos-int? attempt) (uuid? provision-id) (uuid? spend-id)
           (m/validate worker/Config config))
    (placement/with-placement! options id
      #(anomaly/let-ok [[source checkpoint] (eligible! options root-ledger environment id)]
         (let [intent (assoc (index/plan-intent acting request attempt config spend-id launch)
                             :placement/provision-grant-id provision-id)]
           (if (record/matches? source intent)
             (let [entry (record/link source checkpoint intent)]
               (anomaly/let-ok [_ (index/ensure-entry! authority-ledger (record/key-for id) entry)]
                 (resolve! authority-ledger entry)))
             (credential/denied)))))
    (credential/denied)))

(defn ^{:stratum 2} lookup! [{:keys [authority-ledger] :as options} root-ledger environment id]
  (placement/with-placement! options id
    #(anomaly/let-ok [row (ledger/read-entry authority-ledger (record/key-for id))]
       (if (= ledger/absent row)
         {:placement/absent? true}
         (anomaly/let-ok [[source checkpoint] (eligible! options root-ledger environment id)
                          entry (record/checked-link source checkpoint row)]
           (resolve! authority-ledger entry))))))
