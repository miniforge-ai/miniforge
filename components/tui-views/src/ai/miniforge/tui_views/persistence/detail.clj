;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.persistence.detail
  "Fold live or persisted events into the same workflow detail."
  (:require [ai.miniforge.event-stream.interface :as stream]
            [ai.miniforge.tui-views.persistence.artifacts :as artifacts]
            [ai.miniforge.tui-views.persistence.phases :as phases]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} empty-detail
  [workflow-id]
  {:workflow-id workflow-id
   :phases []
   :current-phase nil
   :current-agent nil
   :agent-output ""
   :agents {}
   :evidence nil
   :artifacts []
   :expanded-nodes #{}
   :focused-pane 0
   :selected-pr nil
   :pr-readiness nil
   :pr-risk nil
   :selected-train nil
   :duration-ms nil
   :tokens 0
   :cost-usd 0.0
   :error nil})

(defn ^{:stratum 0} ensure-evidence-intent
  [detail event]
  (if-let [spec (:workflow/spec event)]
    (assoc-in detail [:evidence :intent]
              {:description (or (:name spec)
                                (:workflow/name spec))
               :spec spec})
    detail))

(defn ^{:stratum 0} append-validation-result
  [detail event passed?]
  (update-in detail [:evidence :validation :results]
             (fnil conj [])
             {:gate (:gate/id event)
              :passed? passed?
              :event/type (:event/type event)
              :event/timestamp (:event/timestamp event)}))

(defn- ^{:stratum 0} apply-agent-status
  [detail event status]
  (let [agent (:agent/id event)
        entry {:status status :message (:message event)}]
    (cond-> (-> detail
                (assoc :current-agent (assoc entry :agent agent))
                (assoc-in [:agents agent] entry))
      (= :agent/failed (:event/type event))
      (assoc :error (or (:agent/error event) (:message event))))))

(defn- ^{:stratum 0} apply-agent-chunk
  [detail event]
  (update detail :agent-output str (or (:chunk/delta event) "")))

(defn- ^{:stratum 0} apply-workflow-completed
  [detail event]
  (-> detail
      (assoc :duration-ms (:workflow/duration-ms event))
      (cond->
       (and (some? (:workflow-id detail))
            (= (stream/canonical-workflow-id (:workflow-id detail))
               (stream/canonical-workflow-id (:workflow/id event)))
            (uuid? (:workflow/evidence-bundle-id event)))
        (assoc-in [:evidence :bundle-id] (:workflow/evidence-bundle-id event))

        (:workflow/tokens event) (assoc :tokens (:workflow/tokens event))
        (:workflow/cost-usd event) (assoc :cost-usd (:workflow/cost-usd event)))
      (artifacts/append-artifacts (get detail :current-phase :done) (artifacts/nested-dag-artifacts event))))

(defn- ^{:stratum 0} apply-workflow-failed
  [detail event]
  (-> detail
      (assoc :error (or (:workflow/failure-reason event)
                        (get-in event [:workflow/error-details :message])))
      (artifacts/append-artifacts (get detail :current-phase :failed) (artifacts/nested-dag-artifacts event))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} apply-detail-event
  [detail event]
  (case (:event/type event)
    :workflow/started        (ensure-evidence-intent detail event)
    :workflow/resumed        (assoc detail :error nil)
    :workflow/cancelled      (assoc detail :duration-ms (:workflow/duration-ms event))
    :workflow/phase-started  (phases/apply-phase-started detail event)
    :workflow/phase-completed (phases/apply-phase-completed detail event)
    :agent/started           (apply-agent-status detail event :started)
    :agent/completed         (apply-agent-status detail event :completed)
    :agent/failed            (apply-agent-status detail event :failed)
    :agent/status            (apply-agent-status detail event (:status/type event))
    :agent/chunk             (apply-agent-chunk detail event)
    :gate/started            detail
    :gate/passed             (append-validation-result detail event true)
    :gate/failed             (append-validation-result detail event false)
    :workflow/completed      (apply-workflow-completed detail event)
    :workflow/failed         (apply-workflow-failed detail event)
    detail))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} detail-from-events
  [workflow-id events]
  (reduce apply-detail-event (empty-detail workflow-id) events))

(comment :leave-this-here)
