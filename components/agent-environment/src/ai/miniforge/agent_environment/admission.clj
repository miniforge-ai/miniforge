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
(ns ai.miniforge.agent-environment.admission
  "Whether a request may be admitted: the acting context must be the tenant
   and principal it names, a live provision grant must cover its run and
   task, and the provider must declare the isolation and limits it asks for.
   A request asking for a namespace key also needs the grant's scope to bind
   it and the provider to declare it. Each check returns nil or the refusal
   reason."
  (:require
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.execution-grant.interface :as grant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} provision-effect
  "The grant effect class that authorizes provisioning an environment."
  :effect/provision)

(def ^{:stratum 0} operation-effects
  "The grant effect class each leased operation is rechecked against when
   it runs. Work in an environment runs under the provision grant that
   created it, so revoking or expiring that grant stops further exec, copy,
   export and judge. Readiness, artifacts, cancel and release are absent on
   purpose: they read state or stop work, and must still run after a
   revocation."
  {:environment/model-dispatch :effect/provision
   :environment/exec :effect/provision
   :environment/copy :effect/provision
   :environment/persist-artifacts :effect/provision
   :environment/judge :effect/provision})

(def ^{:stratum 0} provision-count
  "The count one acquire presents; `authorize` compares it to the grant's
   count ceiling. Nothing here tracks a cumulative count."
  1)

(def ^{:stratum 0} provision-scope-keys
  "Only these grant bindings can be matched by an environment provision."
  [:environment/tenant-id :environment/run-id :environment/task-id :environment/namespace-key?])

(def ^{:stratum 0} grant-outcome->reason
  "Refusal reason for each non-authorized `grant/authorize` outcome."
  {:absent :anomalies.agent-environment/grant-absent
   :inactive :anomalies.agent-environment/grant-inactive
   :scope-mismatch :anomalies.agent-environment/grant-scope-mismatch
   :exceeded :anomalies.agent-environment/grant-exceeded})

(defn ^{:stratum 0} tenant-refusal
  [acting tenant-id]
  (when (not= (:acting/tenant-id acting) tenant-id)
    :anomalies.agent-environment/forged-tenant))

(defn- ^{:stratum 0} limits-exceeded?
  [ceiling limits]
  (boolean (some (fn [[axis value]] (> value (get ceiling axis))) limits)))

(defn ^{:stratum 0} principal-refusal
  "Nil when `acting` is the principal that acquired the environment, as its
   admitted `request` records; a lease alone, copied to another principal
   of the same tenant, admits nothing."
  [acting request]
  (when (not= (:acting/principal-id acting) (:environment/principal-id request))
    :anomalies.agent-environment/foreign-principal))

(defn ^{:stratum 0} key-asked?
  "True when `request` asks for a namespace key. A grant allows one when its
   scope binds the same key to true."
  [request]
  (true? (:environment/namespace-key? request)))

(defn ^{:stratum 0} expiry-refusal
  [request now]
  (when (lease/expired? request now)
    :anomalies.agent-environment/request-expired))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} provision-usage
  "The usage an acquire presents: its run and task, and whether it asks for
   a namespace key, as the effect scope."
  [request]
  {:effect/scope (select-keys request provision-scope-keys)
   :usage/count provision-count})

(defn ^{:stratum 1} identity-refusal
  [acting request]
  (or (tenant-refusal acting (:environment/tenant-id request))
      (when (not= (:acting/principal-id acting) (:environment/principal-id request))
        :anomalies.agent-environment/forged-principal)))

(defn ^{:stratum 1} capability-failures
  "Preflight failures the provider's declared capabilities predict."
  [capabilities request]
  (cond-> []
    (not (contains? (:capabilities/isolation capabilities) (:environment/isolation request)))
    (conj :anomalies.agent-environment/isolation-unavailable)

    (limits-exceeded? (:capabilities/max-limits capabilities) (:environment/limits request))
    (conj :anomalies.agent-environment/limits-exceeded)

    (and (key-asked? request) (not (true? (:capabilities/namespace-key? capabilities))))
    (conj :anomalies.agent-environment/namespace-key-unavailable)))

(defn ^{:stratum 1} key-ungranted?
  "True when `request` asks for a namespace key that `grant`'s scope does not
   bind. Scope containment alone lets a grant without the binding authorize
   a request that adds it."
  [grant request]
  (and (key-asked? request) (not (true? (get-in grant [:grant/scope :environment/namespace-key?])))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} grant-refusal
  "Nil when `grant` authorizes `acting` for an `effect-class` effect on
   `request`'s run and task at `now`, and for the namespace key it asks
   for. Delegated grants are refused: no ancestor lookup is supplied.
   Nothing is consumed: a count ceiling is compared with one use per call,
   so rechecks never drain it."
  [effect-class grant acting request now]
  (let [result (grant/authorize grant (provision-usage request) now)]
    (cond
      (nil? grant)
      :anomalies.agent-environment/grant-absent

      (not= effect-class (:grant/effect-class grant))
      :anomalies.agent-environment/grant-wrong-effect

      (not= (str (:acting/principal-id acting)) (:grant/principal grant))
      :anomalies.agent-environment/grant-wrong-principal

      (not (grant/authorized? result))
      (get grant-outcome->reason (:grant/outcome result) :anomalies.agent-environment/grant-denied)

      (key-ungranted? grant request)
      :anomalies.agent-environment/namespace-key-ungranted)))
