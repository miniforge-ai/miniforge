;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.evidence-bundle.control-projection
  "Project recorded control events without replacing their audit facts."
  (:require [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} action-fields
  [:action/id :action/type :action/timestamp :action/requester
   :action/justification :action/target :action/parameters
   :action/approval :action/result :action/pre-state :action/post-state])

(defn- ^{:stratum 0} pairing-key [request-id-field event]
  ;; Legacy executions omit action type. Full stops must never join that index.
  (let [{:action/keys [id type target]} event
        request-id (get event request-id-field)
        workflow-id (:workflow/id event)
        digest (get-in target [:target-context :workflow/identity-digest])]
    (if (= :full-stop type)
      (when (and (uuid? id) (uuid? request-id) (uuid? workflow-id)
                 (= :workflow (:scope/type event) (:target-type target))
                 (= workflow-id (:target-id target))
                 (string? digest) (re-matches #"[0-9a-f]{64}" digest))
        [type id request-id workflow-id digest])
      [::ordinary id])))

(defn- ^{:stratum 0} recorded-result [executed]
  (let [result (:action/result executed)]
    (cond
      (nil? executed) {:status :pending}
      (and (map? result) (contains? result :status)) result
      (response/error? result) (assoc result :status :failure)
      :else result)))

(defn- ^{:stratum 0} observation-fields [requested executed]
  (let [state (select-keys executed [:action/pre-state :action/post-state])]
    (if (= :full-stop (:action/type requested))
      (cond-> (assoc state :action/request-event-id (:event/id requested))
        executed (assoc :action/execution-event-id (:event/id executed)))
      (merge state (select-keys executed [:action/approval])))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} observations [by-request requested]
  (let [matches (some->> (pairing-key :event/id requested) (get by-request))]
    (if (and (= :full-stop (:action/type requested)) (seq matches))
      matches
      [(last matches)])))

(defn- ^{:stratum 1} action-record [requested executed]
  (let [timestamp (get requested :action/timestamp (:event/timestamp requested))
        result (recorded-result executed)]
    (-> (merge (select-keys requested action-fields)
               (observation-fields requested executed))
        (assoc :action/timestamp timestamp :action/result result))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} from-events [requested executed]
  (let [by-request (group-by (partial pairing-key :event/parent-id) executed)]
    (vec (for [request requested
               execution (observations by-request request)]
           (action-record request execution)))))

(comment
  (from-events [] []))
