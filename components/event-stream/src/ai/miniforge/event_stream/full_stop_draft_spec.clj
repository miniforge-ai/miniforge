;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.full-stop-draft-spec
  "N3 §3.15 request and failure evidence. A journal receipt never grants authority."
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

(def ^{:stratum 0 :private true} observation
  [:enum :confirmed :unconfirmed :unavailable :not-attempted])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1 :private true} action
  [:map {:closed true}
   [:event/version [:= "1.0.0"]] [:scope/type [:= :workflow]] [:workflow/id :uuid]
   [:action/id :uuid] [:action/type [:= :full-stop]] [:action/target target]])

(def ^{:stratum 1 :private true} failed
  [:map {:closed true}
   [:status [:= :failure]] [:executed-at inst?]
   [:error [:map {:closed true} [:reason [:enum :audit-unavailable :containment-incomplete]]]]
   [:stop/local-admission observation] [:stop/durable-fence observation]
   [:stop/egress observation] [:stop/access-revocation observation] [:stop/termination observation]
   [:stop/unresolved-effects [:or [:= :unknown] [:vector :uuid]]]])

(def ^{:stratum 1 :private true} request
  [:map {:closed true}
   [:event/type [:= :control-action/requested]]
   [:action/timestamp inst?] [:action/requester requester]
   [:action/justification schema/NonBlankString]
   [:action/approval [:and [:map {:closed true} [:approval-status [:= :approved]]
                            [:required-approvers nat-int?] [:approvers [:vector vote]]]
                       [:fn enough-votes?]]]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} drafts [envelope]
  (let [base (mu/merge envelope action)
        failure [:map {:closed true}
                 [:event/type [:= :control-action/executed]]
                 [:event/parent-id :uuid] [:action/result failed]]]
    [:and [:or (mu/merge base request) (mu/merge base failure)] [:fn same-run?]]))

(comment ::evidence-never-authorizes-dispatch)
