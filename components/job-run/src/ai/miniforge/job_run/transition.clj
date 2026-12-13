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
(ns ai.miniforge.job-run.transition
  "Admits a run and moves it by one event at a time. An event its machine
   does not allow, or one that would leave the run breaking an invariant,
   is refused, and the run stays as it was."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as content-hash]
   [ai.miniforge.fsm.interface :as fsm]
   [ai.miniforge.job-run.acceptance :as acceptance]
   [ai.miniforge.job-run.invariant :as invariant]
   [ai.miniforge.job-run.refusal :as refusal]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} enter
  "`instance` in `state`. `:entered-at` keeps the first time it entered each state."
  [instance state at]
  (-> instance
      (assoc :state state)
      (update :entered-at (partial merge {state at}))))

(defn- ^{:stratum 0} instance-path
  [{:event/keys [dimension control-id]}]
  (if (= :control dimension)
    [:run/controls control-id]
    [:run/dimensions dimension]))

(defn- ^{:stratum 0} next-state
  [machine from to]
  (let [result (fsm/transition-result machine {:_state from} to)]
    (when-not (anomaly/anomaly? result)
      (fsm/current-state result))))

(defn- ^{:stratum 0} with-effects
  [run {:event/keys [dimension to candidate-hash]}]
  (cond-> run
    (= [:execution :running] [dimension to]) (update :run/attempt inc)
    (= [:domain :candidate] [dimension to]) (assoc :run/candidate-hash candidate-hash)))

(defn ^{:stratum 0} next-history-hash
  "The history hash a run has after `event`, from its hash before it."
  [history-hash event]
  (content-hash/content-hash [history-hash event]))

(defn- ^{:stratum 0} broken-invariants
  [model run]
  (into [] (comp (remove (partial invariant/kept? run)) (map :id)) (:invariants model)))

(defn- ^{:stratum 0} stale-intent?
  [run {{:intent/keys [request policy-revision]} :event/control-intent}]
  (when request
    (let [{:keys [job-revision candidate-hash] requested-policy :policy-revision} (:expected request)]
      (or (not= job-revision (:run/revision run))
          (and candidate-hash (not= candidate-hash (:run/candidate-hash run)))
          (and requested-policy (not= requested-policy policy-revision))))))

(defn- ^{:stratum 0} invalid-proof [run]
  (refusal/refusal :conflict :anomalies.job-run/invalid-acceptance-proof {:run/id (:run/id run)}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} recorded
  [run event]
  (-> run
      (update :run/revision inc)
      (assoc :run/history-hash (next-history-hash (:run/history-hash run) event))))

(defn- ^{:stratum 1} moved
  "A control event for a control the run lacks queues it when it names the
   control machine's initial state."
  [model run {:event/keys [dimension to at kind decision control-intent
                          cancel-before-start? acceptance-protocol acceptance-proof] :as event}]
  (let [path (instance-path event)
        current (get-in run path)
        machine (get-in model [:machines dimension])
        queues? (and (nil? current) (= :control dimension) (= to (get-in model [:control :fsm/initial])))
        state (when current (next-state machine (:state current) to))
        bound? (and (= :control dimension) (acceptance/bound-decision? current))
        execution-path [:run/dimensions :execution]
        prestart-state (when (and cancel-before-start? (:intent current) (= :cancel (:kind current))
                                  (= :admitted (:state (get-in run execution-path)))
                                  (= :none (get-in run [:run/dimensions :environment :state])))
                         (next-state (get-in model [:machines :execution]) :admitted :cancelled))
        refused {:run/id (:run/id run) :event event :from (:state current)}]
    (cond
      (and queues? (stale-intent? run event))
      (refusal/refusal :conflict :anomalies.job-run/stale-control-intent {:run/id (:run/id run)})
      queues? (assoc-in run path
                        (enter (cond-> {:kind kind}
                                 decision (assoc :decision decision)
                                 control-intent (assoc :intent control-intent)
                                 acceptance-protocol (assoc :acceptance-protocol acceptance-protocol))
                               to at))
      (nil? current) (refusal/refusal :not-found :anomalies.job-run/unknown-control refused)
      (nil? state) (refusal/refusal :conflict :anomalies.job-run/transition-refused refused)
      (acceptance/direct-decision? run dimension to) (invalid-proof run)
      (and acceptance-proof (not bound?)) (invalid-proof run)
      (and bound? (= :applied to))
      (let [domain-path [:run/dimensions :domain]
            domain (get-in run domain-path)
            target (when (= :validated (:state domain))
                     (next-state (get-in model [:machines :domain]) :validated (acceptance/target (:decision current))))]
        (if (and target (acceptance/matches? run current acceptance-proof))
          (-> run
              (update-in domain-path enter target at)
              (assoc-in path (assoc (enter current state at) :acceptance-proof acceptance-proof)))
          (invalid-proof run)))
      (and bound? (= :verified to) (not (and acceptance-proof (= acceptance-proof (:acceptance-proof current)))))
      (invalid-proof run)
      (and cancel-before-start? (nil? prestart-state))
      (refusal/refusal :conflict :anomalies.job-run/cannot-cancel-before-start {:run/id (:run/id run)})
      :else (cond-> (with-effects (update-in run path enter state at) event)
              prestart-state (update-in execution-path enter prestart-state at)))))

(defn ^{:stratum 1} admit
  [model {:run/keys [created-at] :as admission}]
  (anomaly/let-ok [compiled model]
    (let [history-hash (content-hash/content-hash admission)
          states (update-vals (:dimensions compiled) #(enter {} (:fsm/initial %) created-at))]
      (assoc admission :run/revision 0 :run/attempt 0 :run/history-hash history-hash
             :run/dimensions states :run/controls {}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} transition
  [model run event]
  (anomaly/let-ok [compiled model
                   next-run (moved compiled run event)]
    (if-let [broken (seq (broken-invariants compiled next-run))]
      (refusal/refusal :conflict :anomalies.job-run/invariant-broken
                       {:run/id (:run/id run) :event event :invariants (vec broken)})
      (recorded next-run event))))
