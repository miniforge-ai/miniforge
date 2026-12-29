;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.evidence-bundle.phase-provenance
  "Join retained phase completions to their original producers and exact artifact bytes."
  (:require [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.evidence-bundle.artifact-binding :as artifact]
            [ai.miniforge.evidence-bundle.schema.phase-linkage :as linkage]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} phase-fields
  (into {} (map (fn [field] [(keyword (name field)) field])) linkage/phase-fields))

(defn- ^{:stratum 0} output [{:keys [controller phase-artifacts]} prior owner event id]
  (let [{:keys [descriptor content]} (get phase-artifacts id)
        origin (:artifact/provenance descriptor)
        sources (:provenance/source-artifacts origin)]
    (when (and (not (contains? prior id))
               (artifact/artifact-valid? controller owner id descriptor content)
               (= (:event/id event) (:provenance/created-by-event-id origin))
               (= (:workflow/phase event) (:provenance/phase origin))
               (every? prior sources))
      {:artifact/id id :artifact/digest (get-in descriptor [:record/binding :binding/content-digest])
       :phase/agent (:provenance/agent origin)
       :phase/agent-instance-id (:provenance/agent-instance-id origin)})))

(defn- ^{:stratum 0} completion? [{:keys [controller owners]} [owner event :as pair]]
  (let [ids (:phase/artifacts event)]
    (and (= 2 (count pair)) (some #{owner} owners)
         (= :workflow/phase-completed (:event/type event))
         (journal/verified? controller owner event)
         (nat-int? (:phase/duration-ms event))
         (vector? ids) (every? uuid? ids) (= (count ids) (count (set ids))))))

(defn- ^{:stratum 0} projected? [phase {:keys [position outputs event]}]
  (let [{:keys [start-seq end-seq]} (:phase/event-stream-range phase)
        agent [:phase/agent :phase/agent-instance-id]]
    (and phase (= (:workflow/phase event) (:phase/name phase))
         (= (:phase/artifacts event) (:phase/artifacts phase))
         (= (:phase/duration-ms event) (:phase/duration-ms phase))
         (nat-int? start-seq) (nat-int? end-seq) (<= start-seq position end-seq)
         (every? #(= (select-keys phase agent) (select-keys % agent)) outputs))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} step [context {:keys [prior seen position fence links latest]} pair]
  (when (and (vector? pair) (completion? context pair))
    (let [[owner event] pair
          id (:event/id event)
          seqno (:event/sequence-number event)
          generation (:authority/fence-generation owner)
          field (phase-fields (:workflow/phase event))
          outputs (mapv (partial output context prior owner event) (:phase/artifacts event))
          proof {:event/id id :event/sequence-number seqno
                 :event/digest (get-in event [:record/binding :binding/content-digest])
                 :workflow/attempt-id (:workflow/attempt-id owner)
                 :phase/outputs (mapv #(select-keys % [:artifact/id :artifact/digest]) outputs)}]
      (when (and field (< position seqno) (<= fence generation) (not (contains? seen id)) (every? some? outputs))
        {:prior (into prior (:phase/artifacts event)) :seen (conj seen id)
         :position seqno :fence generation :links (conj links proof)
         :latest (assoc latest field {:position seqno :outputs outputs :event event})}))))

(defn ^{:stratum 1} matched? [latest bundle]
  (let [phases (select-keys bundle linkage/phase-fields)
        id (:evidence-bundle/workflow-id bundle)
        links (filter (partial linkage/workflow-link? id) (:evidence/event-links bundle))
        {:event-links/keys [from-sequence to-sequence]} (first links)]
    (and (= (set (keys phases)) (set (keys latest)))
         (= (boolean (seq latest)) (contains? bundle :evidence/phase-links))
         (= 1 (count links)) (nat-int? from-sequence) (nat-int? to-sequence)
         (every? #(<= from-sequence (:event/sequence-number %) to-sequence) (:evidence/phase-links bundle))
         (every? (fn [[field completion]] (projected? (get phases field) completion)) latest))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verified [{:keys [phase-receipts phase-artifacts] :as context}]
  (when (and (vector? phase-receipts) (map? phase-artifacts))
    (loop [state {:prior #{} :seen #{} :position 0 :fence 0 :links [] :latest {}}
           pending (seq phase-receipts)]
      (if pending
        (when-let [next-state (step context state (first pending))]
          (recur next-state (next pending)))
        (when (= (:prior state) (set (keys phase-artifacts)))
          (select-keys state [:links :latest]))))))

(comment ::authenticated-phase-outputs)
