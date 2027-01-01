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
(ns ai.miniforge.agent-environment-kubernetes.workload
  "Bind the workload to the object returned by its own create, never a
   subsequent lookup under a reusable name."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.readiness :as readiness]
   [ai.miniforge.agent-environment-kubernetes.room :as room]
   [ai.miniforge.agent-environment-kubernetes.room-setup :as room-setup]
   [ai.miniforge.agent-environment-kubernetes.step :as step]
   [ai.miniforge.agent-environment-kubernetes.worker-guard :as guard]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} matches-placement?
  [expected observed]
  (let [placement [:namespace :name :ownerReferences]
        labels (:labels observed)]
    (and (= (select-keys expected placement) (select-keys observed placement))
         (map? labels)
         (every? (fn [[k value]] (= value (get labels (keyword k)))) (:labels expected)))))

(defn- ^{:stratum 0} ready-steps
  "Use the observation after the wait, never the wait's exit or identity."
  [settings run runtime isolation {namespace :namespace pod :name} uid guarded?]
  (cluster/await-ready! run namespace pod (:kubernetes/ready-timeout-seconds settings))
  (let [read-pod (if guarded? cluster/observe-pod cluster/pod-state)
        seen (read-pod run namespace pod)
        original (when (or (nil? uid) (= uid (:pod/uid seen))) seen)]
    (if (or (anomaly/anomaly? seen) (and guarded? (:pod/uid seen) (nil? original)))
      [(step/named :step/pod-ready :outcome/uncertain)]
      (readiness/steps settings runtime (name isolation) original))))

(defn- ^{:stratum 0} applied? [steps]
  (every? #(= :outcome/applied (:step/outcome %)) steps))

(defn- ^{:stratum 0} pod-access
  "Establish pod access and, when requested, bootstrap the room before create."
  [settings run placed request]
  (let [access (cluster/create! run (manifests/pod-access-manifest placed request))
        setup (when (and (cluster/ok? access) (room/requested? request)) (room-setup/bootstrap! settings run placed))]
    (into [(step/named :step/pod-access (cluster/created-outcome access))] setup)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} created-uid
  "Only the provider's workload manifest and its matching create response
   establish this UID. A missing or foreign response supplies no proof."
  [manifest result]
  (let [created (cluster/parsed result)
        metadata (:metadata created)
        uid (:uid metadata)]
    (when (and (string? uid) (not (str/blank? uid)) (not (str/includes? uid "/"))
               (nil? (:deletionTimestamp metadata))
               (= (:apiVersion manifest) (:apiVersion created))
               (= (:kind manifest) (:kind created))
               (matches-placement? (:metadata manifest) metadata))
      uid)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start!
  "Attach only the identity from create, independent of the later readiness check.
   Read the deadline clock after room setup and do not send an expired workload."
  [settings run isolation placed request clock guarded?]
  (let [runtime (get-in settings [:kubernetes/runtimes isolation])
        access (pod-access settings run placed request)
        policy (when (and (:target/placement-id placed) (applied? access)) (guard/install! settings run placed guarded?))
        setup (into access (:policy/steps policy))
        now (when (applied? setup) (clock))
        ended? (and now (room/requested? request) (< (room/deadline-seconds request now) 1))
        manifest (when (and now (not ended?)) (manifests/pod-manifest settings runtime placed request now))
        manifest (cond-> manifest
                   (and manifest policy) (assoc-in [:metadata :annotations "miniforge.ai/worker-policy-uid"] (:policy/uid policy)))
        pod (when manifest (cluster/create! run manifest))
        uid (when pod (created-uid manifest pod))
        unconfirmed? (and guarded? pod (cluster/ok? pod) (nil? uid))
        steps (cond-> setup
                ended? (conj (step/named :step/workload :outcome/failed))
                pod (conj (step/named :step/workload (cluster/created-outcome pod)))
                unconfirmed? (conj (step/named :step/workload-identity :outcome/uncertain))
                (and pod (not unconfirmed?) (:target/placement-id placed)) (conj (step/checked :step/workload-identity uid)))]
    (delay
      (cond-> {:provision/steps steps}
        uid (assoc :provision/workload-uid uid)
        (and pod (cluster/ok? pod) (not unconfirmed?))
        (update :provision/steps into (ready-steps settings run runtime isolation (:metadata manifest) uid guarded?))))))
