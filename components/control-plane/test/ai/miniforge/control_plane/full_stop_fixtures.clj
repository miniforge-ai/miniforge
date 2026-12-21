;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.full-stop-fixtures
  (:require [ai.miniforge.workflow-identity.interface :as identity])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now (Instant/parse "2026-12-19T00:00:00Z"))

(def ^{:stratum 0} operator "operator")

(def ^{:stratum 0} approvers ["alice" "bob"])

(def ^{:stratum 0} digest (apply str (repeat 64 "a")))

(def ^{:stratum 0 :private true} permissions
  {:workflows {:pause false :resume false :retry false :cancel true
               :rollback false :force-complete false :full-stop true}
   :agents {:quarantine false :adjust-budget false :inject-context false}
   :fleet {:emergency-stop true :drain false :scale false}
   :approvals {:gate-override false :budget-escalation false}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} signed-run [controller runtime]
  (let [subject {:workflow/id (random-uuid) :tenant/id (random-uuid) :authority/root-id "trusted"}
        claims (assoc subject :principal/id (random-uuid)
                      :workflow/definition-id :test/build :workflow/definition-version "1"
                      :workflow/definition-digest digest :workflow/spec-digest digest
                      :workflow/contract-digest digest :workflow/intent-digest digest
                      :execution/mode :governed :execution/isolation :capsule
                      :execution/allowed-runtime-classes #{runtime} :execution/constraints-digest digest
                      :policy/revision "v1" :policy/digest digest)
        envelope (identity/issue controller (str now) claims)]
    {:subject (assoc subject :workflow/identity-digest (:identity/digest envelope)) :envelope envelope}))

(defn ^{:stratum 1} vote [principal]
  {:principal principal :decision :approved :timestamp now})

(defn- ^{:stratum 1} scoped [requester target]
  {:requester requester :target target :policy/digest digest
   :rbac/role :incident-commander :rbac/permissions permissions
   :rbac/constraints {:workflow-patterns [(str (:target-id target))]
                      :time-windows [{:start now :end (.plusSeconds now 90)}]
                      :require-mfa? true}
   :approval/min-approvers 2 :approval/eligible (conj (set approvers) operator)
   :approval/require-different-principal? true :approval/timeout-ms 30000})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} scenario [{:workflow/keys [id identity-digest]}]
  (let [requester {:principal operator :listener-id (random-uuid) :capability :control}
        target {:target-id id :target-type :workflow :target-context {:workflow/identity-digest identity-digest}}
        action {:action/id (random-uuid) :action/type :full-stop :action/timestamp now
                :action/target target :action/requester requester :action/justification "Contain this run"}
        session {:requester requester :mfa? true :expires-at (.plusSeconds now 60)}
        access (scoped requester target)]
    {:action action :access access :session session
     :decision {:action action :access access :mfa? true :approval/status :approved
                :approval/approvers (mapv vote approvers)}}))

(comment ::authenticated-operator)
