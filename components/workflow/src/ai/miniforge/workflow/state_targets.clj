;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.state-targets
  "Where each phase goes when it succeeds and when it fails."
  (:require [ai.miniforge.workflow.state-identity :as identity]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} next-index [entries {:keys [index config]}]
  (when (and (not (:terminal? config)) (< (inc index) (count entries))) (inc index)))

(defn ^{:stratum 0} redirect-target
  "State id the phase's :on-fail names, or nil when it names none."
  [entries {:keys [config]}]
  (some->> (:on-fail config) (identity/first-phase-index entries) (nth entries) :state-id))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} success-target [entries {:keys [config] :as entry}]
  (let [explicit (identity/first-phase-index entries (:on-success config))
        index (if (some? explicit) explicit (next-index entries entry))]
    (get-in entries [index :state-id] :completed)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} phase-graph
  "State id -> the phase states its success and its failure lead to."
  [entries]
  (into {}
        (map (juxt :state-id (juxt (partial success-target entries) (partial redirect-target entries))))
        entries))

(comment ::phase-outcome-targets)
