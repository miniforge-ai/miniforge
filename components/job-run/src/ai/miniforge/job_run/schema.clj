;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.job-run.schema
  "Schemas of the run model's bundled definition, of a run's admission, of
   a run and of the events that move a run."
  (:require
   [ai.miniforge.caller-identity.interface :as caller-identity]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-run.refusal :as refusal]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} DimensionStates
  "Per dimension, a non-empty set of that dimension's states."
  (into [:map {:closed true}]
        (for [[dimension states] (dissoc contract/run-states :control)]
          [dimension {:optional true} [:set {:min 1} (into [:enum] states)]])))

(def ^{:stratum 0} dimensions
  "The dimensions a run is in one state of at a time; controls are many."
  (sort (keys (dissoc contract/run-states :control))))

(def ^{:stratum 0} Admission
  [:map {:closed true}
   [:run/id :uuid]
   [:run/workflow contract/WorkflowRef]
   [:run/created-at contract/Timestamp]
   [:run/policy-revision caller-identity/PolicyRevision]])

(def ^{:stratum 0} ControlIntent
  "A decoded control and the authenticated actor and authorization revision
   that the service recorded when it queued the control."
  [:map {:closed true}
   [:intent/request contract/ControlRequest]
   [:intent/tenant-id :uuid]
   [:intent/principal-id :uuid]
   [:intent/policy-revision caller-identity/PolicyRevision]])

(def ^{:stratum 0} AcceptanceProof
  "Opaque receipt reference and the binding the trusted application confirmed."
  [:map {:closed true}
   [:proof/receipt-id :uuid]
   [:proof/run-id :uuid]
   [:proof/control-id :uuid]
   [:proof/sha256 contract/Sha256Hex]
   [:proof/candidate-hash contract/Sha256Hex]
   [:proof/policy-revision caller-identity/PolicyRevision]
   [:proof/decision contract/Decision]])

(def ^{:stratum 0} ControlProof
  "Private reference tying a provider effect to one run, attempt and intent."
  [:map {:closed true}
   [:proof/receipt-id :uuid]
   [:proof/run-id :uuid]
   [:proof/control-id :uuid]
   [:proof/attempt [:int {:min 0}]]
   [:proof/intent-hash contract/Sha256Hex]
   [:proof/sha256 contract/Sha256Hex]])

(defn- ^{:stratum 0} instance
  "A machine instance in one of `states`, with the first time it entered each."
  [states]
  (let [state (into [:enum] states)]
    [:map {:closed true}
     [:state state]
     [:entered-at [:map-of state contract/Timestamp]]]))

(defn- ^{:stratum 0} decision-fits-the-kind?
  "A control of a decision kind carries its decision; any other carries none."
  [{:keys [kind] :as control}]
  (= (contract/decision-kind? kind) (contains? control :decision)))

(def ^{:stratum 0 :private true} StateEntered
  "An instance that has the time it entered its current state."
  [:fn {:error/message (refusal/t :schema.job-run/state-entered)}
   (fn [{:keys [state entered-at]}] (contains? entered-at state))])

(defn ^{:stratum 0} machines
  "Every machine of `definition`, keyed by the dimension it runs."
  [definition]
  (assoc (:dimensions definition) :control (:control definition)))

(defn- ^{:stratum 0} well-formed?
  "The initial state is declared; each event enters the declared state it names."
  [{:fsm/keys [initial states]}]
  (let [declared (set (keys states))]
    (and (contains? declared initial)
         (every? (fn [[event target]] (and (= event target) (contains? declared target)))
                 (mapcat :on (vals states))))))

(defn- ^{:stratum 0} intent-fits-the-event?
  [{:event/keys [control-id kind decision] {request :intent/request} :event/control-intent}]
  (= [control-id kind decision] [(:control-id request) (:kind request) (get-in request [:payload :decision])]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} fields-fit-the-event?
  "A control event names its control; the one that queues it names its kind
   and, for a decision kind, the decision. Only entering `:candidate` has a hash."
  [{:event/keys [dimension to kind] :as event}]
  (let [control? (= :control dimension)
        queued? (and control? (= :queued to))
        candidate? (= [:domain :candidate] [dimension to])]
    (and (= control? (contains? event :event/control-id))
         (= queued? (contains? event :event/kind))
         (= (and queued? (contract/decision-kind? kind)) (contains? event :event/decision))
         (or (not (contains? event :event/control-intent)) (and queued? (intent-fits-the-event? event)))
         (or (not (contains? event :event/acceptance-protocol))
             (and queued? (= :acceptance-decision kind) (contains? event :event/control-intent)))
         (or (not (:event/provider-control? event))
             (and queued? (#{:input :cancel :approval-decision} kind) (:event/control-intent event)))
         (or (not (:event/control-proof event))
             (and control? (#{:applied :verified} to)
                  (not (:event/acceptance-proof event)) (not (:event/cancel-before-start? event))))
         (or (not (contains? event :event/acceptance-proof)) (and control? (#{:applied :verified} to)))
         (or (not (contains? event :event/cancel-before-start?)) (= [:control :applied] [dimension to]))
         (= candidate? (contains? event :event/candidate-hash)))))

(def ^{:stratum 1} Run
  "A run as `admit` makes it and `transition` keeps it. Each instance has
   the time it entered its current state, and each control the time it was
   queued, which its status reports as requested."
  (into Admission
        [[:run/revision [:int {:min 0}]]
         [:run/attempt [:int {:min 0}]]
         [:run/history-hash contract/Sha256Hex]
         [:run/candidate-hash {:optional true} contract/Sha256Hex]
         [:run/dimensions (into [:map {:closed true}]
                                (for [[dimension states] (dissoc contract/run-states :control)]
                                  [dimension [:and (instance states) StateEntered]]))]
         [:run/controls [:map-of :uuid [:and
                                        (conj (instance (:control contract/run-states))
                                              [:kind contract/ControlKind]
                                              [:intent {:optional true} ControlIntent]
                                              [:acceptance-protocol {:optional true} [:= :receipt-v1]]
                                              [:acceptance-proof {:optional true} AcceptanceProof]
                                              [:provider-attempt {:optional true} [:int {:min 0}]]
                                              [:control-proof {:optional true} ControlProof]
                                              [:decision {:optional true} contract/Decision])
                                        [:map [:entered-at [:map [:queued contract/Timestamp]]]]
                                        StateEntered
                                        [:fn {:error/message (refusal/t :schema.job-run/control-decision)}
                                         decision-fits-the-kind?]]]]]))

(def ^{:stratum 1} Machine
  "An fsm machine definition whose events are named by the state they enter."
  [:and
   [:map
    [:fsm/id :keyword]
    [:fsm/initial :keyword]
    [:fsm/states [:map-of :keyword [:map {:closed true}
                                    [:on {:optional true} [:map-of :keyword :keyword]]
                                    [:type {:optional true} [:= :final]]]]]]
   [:fn well-formed?]])

(def ^{:stratum 1} Condition
  (conj DimensionStates
        [:entered {:optional true} DimensionStates]
        [:control {:optional true} [:map {:closed true}
                                    [:kind contract/ControlKind]
                                    [:decision {:optional true} contract/Decision]
                                    [:provider-backed? {:optional true} :boolean]
                                    [:states [:set {:min 1} (into [:enum] (:control contract/run-states))]]]]))

(defn- ^{:stratum 1} contract-states?
  [definition]
  (= (update-vals (machines definition) (comp set keys :fsm/states))
     (update-vals contract/run-states set)))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Event
  [:and
   [:map {:closed true}
    [:event/dimension (into [:enum] (keys contract/run-states))]
    [:event/to :keyword]
    [:event/at contract/Timestamp]
    [:event/control-id {:optional true} :uuid]
    [:event/kind {:optional true} contract/ControlKind]
    [:event/decision {:optional true} contract/Decision]
    [:event/control-intent {:optional true} ControlIntent]
    [:event/acceptance-protocol {:optional true} [:= :receipt-v1]]
    [:event/acceptance-proof {:optional true} AcceptanceProof]
    [:event/provider-control? {:optional true} [:= true]]
    [:event/control-proof {:optional true} ControlProof]
    [:event/cancel-before-start? {:optional true} [:= true]]
    [:event/candidate-hash {:optional true} contract/Sha256Hex]]
   [:fn fields-fit-the-event?]])

(def ^{:stratum 2} Model
  [:and
   [:map {:closed true}
    [:dimensions (into [:map {:closed true}] (for [dimension dimensions] [dimension Machine]))]
    [:control Machine]
    [:invariants [:vector [:map {:closed true}
                           [:id :keyword]
                           [:if Condition]
                           [:then Condition]]]]]
   [:fn contract-states?]])
