;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.persistence.phases
  "Apply phase lifecycle events to a workflow snapshot."
  (:require [ai.miniforge.tui-views.persistence.artifacts :as artifacts]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} event-phase
  [event]
  (or (:workflow/phase event) (:phase event)))

(defn ^{:stratum 0} phase-status
  [outcome]
  (case outcome
    :failure    :failed
    :failed     :failed
    :blocked    :failed
    :skipped    :skipped
    :success    :success
    :redirected :success
    :running))

(defn ^{:stratum 0} update-phase-entry
  [phases phase status duration-ms & [{:keys [tokens cost-usd]}]]
  (let [entry (cond-> {:phase phase :status status}
                duration-ms (assoc :duration-ms duration-ms)
                tokens (assoc :tokens tokens)
                cost-usd (assoc :cost-usd cost-usd))
        idx (first (keep-indexed (fn [i p] (when (= phase (:phase p)) i)) phases))]
    (if idx
      (assoc phases idx (merge (get phases idx) entry))
      (conj (vec phases) entry))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} apply-phase-started
  [detail event]
  (let [phase (event-phase event)]
    (-> detail
        (assoc :current-phase phase)
        (update :phases update-phase-entry phase :running nil))))

(defn ^{:stratum 1} apply-phase-completed
  [detail event]
  (let [phase (event-phase event)
        outcome (:phase/outcome event)
        duration-ms (:phase/duration-ms event)
        artifacts (:phase/artifacts event)
        tokens (:phase/tokens event)
        cost-usd (:phase/cost-usd event)]
    (-> detail
        (assoc :current-phase phase)
        (update :phases update-phase-entry phase (phase-status outcome) duration-ms
                {:tokens tokens :cost-usd cost-usd})
        (artifacts/append-artifacts phase artifacts)
        (cond->
         tokens (update :tokens + tokens)
         cost-usd (update :cost-usd + cost-usd)))))

(comment :leave-this-here)
