;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.full-stop-draft-spec
  "N3 §3.15 request evidence only. A journal receipt never grants authority."
  (:require [ai.miniforge.schema.interface :as schema]
            [malli.util :as mu]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} target
  [:map {:closed true}
   [:target-type [:= :workflow]]
   [:target-id :uuid]
   [:target-context [:map {:closed true} [:workflow/identity-digest [:re #"\A[0-9a-f]{64}\z"]]]]])

(def ^{:stratum 0 :private true} requester
  [:map {:closed true} [:principal schema/NonBlankString] [:listener-id :uuid] [:capability [:= :control]]])

(def ^{:stratum 0 :private true} vote
  [:map {:closed true} [:principal schema/NonBlankString] [:timestamp inst?] [:decision [:= :approved]]])

(defn- ^{:stratum 0} enough-votes? [{:keys [required-approvers approvers]}]
  (let [principals (mapv :principal approvers)]
    (and (>= (count principals) required-approvers)
         (= (count principals) (count (set principals))))))

(defn- ^{:stratum 0} same-run? [event]
  (= (:workflow/id event) (get-in event [:action/target :target-id])))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1 :private true} request
  [:map {:closed true}
   [:event/type [:= :control-action/requested]] [:event/version [:= "1.0.0"]]
   [:scope/type [:= :workflow]] [:workflow/id :uuid]
   [:action/id :uuid] [:action/type [:= :full-stop]] [:action/timestamp inst?]
   [:action/target target] [:action/requester requester]
   [:action/justification schema/NonBlankString]
   [:action/approval [:and [:map {:closed true} [:approval-status [:= :approved]]
                            [:required-approvers nat-int?] [:approvers [:vector vote]]]
                       [:fn enough-votes?]]]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} request-draft [envelope]
  [:and (mu/merge envelope request) [:fn same-run?]])

(comment ::no-execution-or-dispatch)
