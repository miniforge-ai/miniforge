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
(ns ai.miniforge.sandbox-http.orders-runtime
  "API surface class 1. Prepare a private orders provider for one create."
  (:require
   [ai.miniforge.agent-environment.interface.protocol :as provider]
   [ai.miniforge.agent-environment-kubernetes.interface :as kube]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-data.interface :as data]
   [ai.miniforge.sandbox-data.interface.dispatch :as dispatch]
   [ai.miniforge.sandbox-http.orders-credential :as credential]
   [ai.miniforge.sandbox-http.orders-installation :as installation]
   [ai.miniforge.sandbox-http.response :as response])
  (:import (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} held? [fence]
  (and (instance? ReentrantLock fence) (.isHeldByCurrentThread ^ReentrantLock fence)
       (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} local? [settings]
  (and (response/plain? settings)
       (not-any? #(contains? settings %) [:kubernetes/services :kubernetes/worker-egress :kubernetes/room-api])
       (every? #(and (string? %) (.isAbsolute (java.io.File. ^String %)))
               ((juxt :kubernetes/kubectl :kubernetes/kubeconfig) settings))
       (nil? (kube/settings-failure settings))))

(defn- ^{:stratum 0} binding! [{:keys [tenant target installation credentials]} basis]
  (let [scope {:tenant tenant :target target :operation (:operation-id basis) :generation 1
               :run (get-in basis [:scope :environment/run-id])
               :environment (get-in basis [:scope :environment/task-id])}
        pin (installation/lookup! installation scope)]
    (when (and pin (credential/invoke! credentials scope pin (constantly true))) pin)))

(defn- ^{:stratum 0} placement [basis {:keys [approval input]} runtime clock]
  (let [matches? (= (provider/capabilities runtime) (get-in input [:target :capabilities]))
        result (when matches? (dispatch/resolve-orders basis approval input (clock)))]
    (when (= :isolation/shared-kernel (get-in result [:environment :environment/isolation])) result)))

(defn- ^{:stratum 0} build [review pin services]
  (let [installed (mapv #(assoc % :service/env {"PROBE_DIGEST" (:verifier pin)}) services)
        runtime (kube/create-provider (assoc (:settings review) :kubernetes/services installed))]
    (when-not (anomaly/anomaly? runtime) {:provider runtime :pin pin})))

(defn- ^{:stratum 0} pair! [basis recheck {:keys [provider pin]}]
  (let [resolve! (partial recheck pin provider)]
    (when (resolve! basis) {:provider provider :resolve! resolve!})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} recheck! [{:keys [fence approved! clock] :as config} original pin runtime basis]
  (when (and (held? fence) (= basis (get-in original [:approval :admission]))
             (= original (approved! basis)) (held? fence) (= pin (binding! config basis)) (held? fence))
    (placement basis original runtime clock)))

(defn- ^{:stratum 1} reviewed! [{:keys [principal tenant target approved! clock]} basis]
  (let [{:keys [approval settings] :as review} (approved! basis)]
    (when (and (response/plain? review) (= principal (:principal approval))
               (= tenant (get-in basis [:scope :environment/tenant-id])) (= target (:target approval))
               (local? settings) (placement basis review (kube/create-provider settings) clock))
      review)))

(defn- ^{:stratum 1} install [review basis pin]
  (some->> (data/local-orders (:input review) (get-in basis [:request :plan-digest]))
           :services
           (build review pin)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} prepare!
  "Under the service fence, supply trusted installation ports and the live
   provision input. approved! must authenticate the original approval and
   return it with current settings and verified target inputs under that
   same lock. Supply the paired provider and resolver to one worker only.
   No cluster calls. Require separate preflight and launch authority."
  [{:keys [approved! clock fence] :as config} basis]
  (when (and (held? fence) (fn? approved!) (fn? clock) (response/plain? basis))
    (let [review (reviewed! config basis)
          pin (when (and review (held? fence)) (binding! config basis))]
      (some->> pin (install review basis) (pair! basis (partial recheck! config review))))))

(comment (prepare! {} nil))
