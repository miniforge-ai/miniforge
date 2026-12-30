;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase.interface.gate
  "How a phase handler reads the workflow's gate outcome for the current attempt."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} gate-failed?
  "True when the workflow's gate validation failed this phase map: its gates
   denied the decision, or the decision was not acknowledged. Gate validation
   runs between :enter and :leave, so a :leave handler or verdict function
   checks this before it records or publishes success, or performs an effect
   the gates were meant to authorize."
  [phase]
  (or (= :failed (:phase/status phase))
      (contains? phase :phase/decision-unacknowledged)))

(defn ^{:stratum 0} unfinished-reason
  "Why the checks behind PHASE's gate denial never finished (the errors'
   `:check/unfinished` texts), when every error of every failed gate is one
   of those: nothing was found wrong with the code. Nil otherwise, also
   when a gate failed without saying why."
  [phase]
  (let [errors-by-gate (map :errors (get phase :phase/gate-failures))]
    (when (and (seq errors-by-gate)
               (every? #(and (seq %) (every? :check/unfinished %)) errors-by-gate))
      (str/join " " (map :check/unfinished (mapcat identity errors-by-gate))))))

(defn- ^{:stratum 0} no-assessment? [finding]
  (or (:check/unfinished finding) (:semantic/judge-failure finding)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} code-error
  "A mixed error's original message can contain unassessed sites. Use
   assessed-only text when supplied, otherwise retain structured findings
   without that aggregate message. Never modify the recorded gate."
  [error]
  (when-not (no-assessment? error)
    (let [hits (get-in error [:location :matches])]
      (if (and (sequential? hits) (some no-assessment? hits))
        (when-let [kept (not-empty (vec (remove no-assessment? hits)))]
          (cond-> (-> error
                      (dissoc :message :repair/message)
                      (assoc-in [:location :matches] kept))
            (:file (first kept)) (assoc-in [:location :path] (:file (first kept)))
            (:repair/message error) (assoc :message (:repair/message error))))
        error))))

(defn ^{:stratum 1} completed-status
  "The :status a :leave handler records for a phase that finished its own
   work: :completed, unless the phase's gates failed."
  [phase]
  (if (gate-failed? phase) :failed :completed))

(defn ^{:stratum 1} count-completed
  "Add phase-kw to [:execution :phases-completed] unless the phase in ctx
   failed its gates."
  [ctx phase-kw]
  (cond-> ctx
    (not (gate-failed? (:phase ctx)))
    (update-in [:execution :phases-completed] (fnil conj []) phase-kw)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} code-failures
  "GATE-FAILURES ([{:gate :errors} ..]) as an implementer can act on them:
   without the errors of checks that never finished, or the gates that had
   no others."
  [gate-failures]
  (keep (fn [{:keys [errors] :as failure}]
          (if (seq errors)
            (when-let [kept (not-empty (vec (keep code-error errors)))]
              (assoc failure :errors kept))
            failure))
        gate-failures))

(comment
  (gate-failed? {:phase/status :failed})
  (completed-status {:phase/status :failed}))
