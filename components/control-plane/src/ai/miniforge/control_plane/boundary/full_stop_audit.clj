;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.boundary.full-stop-audit
  "Publish request evidence only. A retry must not authorize or dispatch work."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.control-plane.messages :as messages]
            [ai.miniforge.event-stream.interface :as events]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} failure [reason]
  {:audit/status :failed :audit/reason reason})

(defn- ^{:stratum 0} request [stream {:keys [action access] :approval/keys [status approvers]}]
  (let [workflow-id (get-in action [:action/target :target-id])
        envelope (events/create-event-draft stream :control-action/requested workflow-id
                                            (messages/t :full-stop/requested))]
    (when-not (anomaly/any-anomaly? envelope)
      (assoc (merge envelope action) :scope/type :workflow
             :action/approval {:approval-status status :approvers approvers
                               :required-approvers (:approval/min-approvers access)}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} retained-draft! [retained stream evidence]
  ;; Only the first draft may reach publication, even on concurrent retry.
  (when-not @retained
    (when-let [draft (request stream evidence)]
      (compare-and-set! retained nil draft)))
  @retained)

(defn- ^{:stratum 1} publish! [stream draft]
  (let [receipt (events/publish-persisted! stream draft)]
    (if (and (map? receipt) (nat-int? (:event/sequence-number receipt))
             (= draft (dissoc receipt :event/sequence-number)))
      {:audit/status :recorded :audit/receipt receipt}
      (failure :audit/unconfirmed))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} record! [current-stream! retained evidence]
  (try+
    (let [stream (current-stream!)]
      (if-not (events/current-event-stream? stream)
        (failure :audit/no-current-stream)
        (if-let [draft (retained-draft! retained stream evidence)]
          (publish! stream draft)
          (failure :audit/no-draft))))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (failure :audit/interrupted))
    (catch failure/nonfatal? _ (failure :audit/unavailable))))

(comment ::no-provider-or-workload-ports)
