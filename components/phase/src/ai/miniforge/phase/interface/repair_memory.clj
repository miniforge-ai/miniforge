;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase.interface.repair-memory
  "API surface class 1 (internal domain boundary). N2D.RM.
   Workflow and implementer code exchange EDN in the same process.
   The selected execution snapshot is the entire read surface."
  (:require [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.phase.repair-observation :as observation]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} retention 32)

(def ^{:stratum 0} recent-count 3)

(defn- ^{:stratum 0} task-paths [ctx]
  (let [paths (get-in ctx [:execution/input :files-in-scope])]
    (when (and (= :local (:execution/mode ctx))
               (fn? (get-in ctx [:execution/opts :repair-memory/read?]))
               (coll? paths))
      (->> paths
           (keep #(when (string? %) (not-empty (str/trim %))))
           distinct vec))))

(defn- ^{:stratum 0} binding-for [ctx paths]
  (let [origin (:execution/origin-id ctx)
        workflow (:execution/workflow-id ctx)
        version (:execution/workflow-version ctx)
        task (get-in ctx [:execution/input :task/id])
        acting (:execution/acting ctx)
        tenant (:acting/tenant-id acting)
        principal (:acting/principal-id acting)]
    (when (and (= :local (:execution/mode ctx))
               (fn? (get-in ctx [:execution/opts :repair-memory/read?]))
               (uuid? (:execution/id ctx)) (uuid? origin) (keyword? workflow)
               (or (nil? version) (string? version))
               (or (nil? acting) (and (uuid? tenant) (uuid? principal)))
               (or (nil? task) (keyword? task) (uuid? task) (string? task)))
      {:origin origin :workflow workflow :version version :task task
       :tenant tenant :principal principal :files (when (seq paths) (hash/content-hash paths))})))

(defn- ^{:stratum 0} permitted? [ctx scope]
  (let [authorize (get-in ctx [:execution/opts :repair-memory/read?])]
    (and scope (fn? authorize)
         (try
           (true? (authorize {:scope scope :attempt (:execution/id ctx)
                              :purpose :repair :destination :implementer}))
           (catch Exception _ false)))))

(defn- ^{:stratum 0} ordered? [rows limit]
  (and (vector? rows) (<= 1 (count rows) limit)
       (every? map? rows) (every? observation/valid? rows)
       (every? (fn [[a b]] (= (:position b) (inc' (:position a))))
               (partition 2 1 rows))
       (or (= limit (count rows)) (= 1 (:position (first rows))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} history [ctx scope]
  (let [memory (:execution/repair-memory ctx)]
    (when (and scope (map? memory) (= #{:version :scope :rows} (set (keys memory)))
               (= 1 (:version memory)) (= scope (:scope memory))
               (ordered? (:rows memory) retention))
      (:rows memory))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} record-result
  "Append once in process-phase-result. Neither restoration nor projection
   calls this writer. A foreign or corrupt prefix cannot be extended."
  [ctx phase result]
  (let [paths (task-paths ctx)
        scope (binding-for ctx paths)
        rows (history ctx scope)
        last-position (or (:position (peek rows)) 0)]
    (if (and scope (observation/phases phase)
             (or rows (not (contains? ctx :execution/repair-memory)))
             (< last-position Long/MAX_VALUE))
      (let [row (observation/observation (:execution/id ctx) (inc last-position) phase result paths)]
        (assoc ctx :execution/repair-memory
               {:version 1 :scope scope :rows (vec (take-last retention (conj (or rows []) row)))}))
      ctx)))

(defn ^{:stratum 2} recent
  "Current local implementer's projection. Source positions resolve in
   this snapshot. Attempt UUIDs, actor and artifact identities stay local."
  [ctx]
  (let [scope (binding-for ctx (task-paths ctx))]
    (when (and (= :implement (:execution/current-phase ctx)) (permitted? ctx scope))
      (when-let [rows (history ctx scope)]
        (mapv #(select-keys % [:position :phase :outcome :reported :unassessed
                               :unfinished :judge-failed :rules])
              (take-last recent-count rows))))))

(comment ::repair-memory)
