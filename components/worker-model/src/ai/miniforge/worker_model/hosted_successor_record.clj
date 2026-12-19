;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.hosted-successor-record
  "Exact predecessor and admitted successor intent binding."
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.agent-worker.interface :as worker]
            [ai.miniforge.ledger-store.interface.protocol :as ledger]
            [ai.miniforge.tenancy.interface :as tenancy]
            [ai.miniforge.worker-model.workload-credential :as credential]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} key-for [id]
  [:worker-model/placement-successor id])

(defn- ^{:stratum 0} source-scope [binding]
  ((juxt :worker/tenant-id :worker/run-id :worker/task-id :worker/principal-id) binding))

(defn- ^{:stratum 0} destination-scope [request]
  ((juxt :environment/tenant-id :environment/run-id :environment/task-id :environment/principal-id) request))

(defn ^{:stratum 0} link [source accepted intent]
  {:successor/source-id (:placement/id source) :successor/accepted accepted
   :successor/intent (assoc intent :placement/predecessor-id (:placement/id source))})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} matches? [source intent]
  (let [binding (:placement/binding source)]
    (and (m/validate worker/Binding binding)
         (m/validate env/Request (:placement/request intent))
         (m/validate tenancy/ActingContext (:placement/acting intent))
         (uuid? (:placement/provision-grant-id intent)) (uuid? (:placement/grant-id intent))
         (every? #(and (string? %) (re-matches #"[0-9a-f]{64}" %))
                 [(get-in intent [:placement/request :environment/placement-id])
                  (:placement/prompt-digest intent) (:placement/launch-digest intent)])
         (= ((juxt :acting/tenant-id :acting/principal-id) (:placement/acting intent))
            ((juxt :worker/tenant-id :worker/principal-id) binding))
         (= (source-scope binding) (destination-scope (:placement/request intent)))
         (= (inc (:worker/attempt binding)) (:placement/attempt intent))
         (= (:worker/config-digest binding) (:placement/config-digest intent))
         (not= (:placement/id source) (get-in intent [:placement/request :environment/placement-id])))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} checked-link [source accepted row]
  (let [entry (:ledger/entry row)
        intent (:successor/intent entry)]
    (cond
      (= ledger/absent row) nil
      (and (= 1 (:ledger/revision row)) (map? entry) (matches? source intent)
           (= entry (link source accepted intent))) entry
      :else (credential/denied))))
