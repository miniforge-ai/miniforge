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
(ns ai.miniforge.sandbox-http.local-routes
  "API surface class 1. Bind each installed route to the authenticated local session."
  (:require
   [ai.miniforge.sandbox-http.capabilities :as capabilities]
   [ai.miniforge.sandbox-http.catalog :as catalog]
   [ai.miniforge.sandbox-http.inventory :as inventory]
   [ai.miniforge.sandbox-http.operations :as operations]
   [ai.miniforge.sandbox-http.plan :as plan]
   [ai.miniforge.sandbox-http.response :as response])
  (:import (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} held? [fence]
  (and (instance? ReentrantLock fence) (.isHeldByCurrentThread ^ReentrantLock fence)
       (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} matches? [owner session {:keys [principal caller] :as context} command]
  (and (uuid? session) (= session (:session context))
       (response/plain? principal) (= :human (:principal/kind principal))
       (= principal (:identity/principal owner))
       (uuid? (:principal command)) (= (:principal command) (:principal/id principal))
       (string? caller) (= caller (:identity/caller owner) (:caller command))
       (uuid? (:tenant command))
       (= (:tenant command) (:principal/tenant-id principal) (get-in owner [:identity/tenant :tenant/id]))))

(defn- ^{:stratum 0} visible? [{:keys [snapshot principal checker]} _ {:keys [tenant project] :as row}]
  (let [decision (fn [[action kind]]
                   (checker snapshot principal action
                            {:kind (keyword "sandbox" (name kind)) :tenant tenant
                             :id (get row kind) :project project}))
        decisions (mapv decision [[:sandbox/discover :project] [:sandbox/read :definition] [:sandbox/read :dataset]])]
    (cond
      (not-every? #{:allow :deny} decisions) :indeterminate
      (every? #{:allow} decisions) :allow
      :else :deny)))

(defn- ^{:stratum 0} ready? [tenant revision {:keys [checker snapshot]}]
  (and (fn? checker) (response/plain? snapshot) (= tenant (:tenant snapshot))
       (pos-int? (:revision snapshot)) (pos-int? revision) (= revision (:mapping-revision snapshot))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} serve! [{:keys [owner fence resolve! policy-revision target] :as service} route sid command]
  (let [live (when (and (held? fence) (uuid? sid)) (resolve! sid))
        {:keys [context definitions rows confirm! review allow? policy-project]} (when (response/plain? live) live)]
    (cond
      (not (and (held? fence) (response/plain? context) (response/plain? command))) {:status 503}
      (not (matches? owner sid context command)) {:status 401}
      (not (and (= 4 (count command)) (= route (capabilities/operation command)))) {:status 400}
      (not (and (= target (:target live)) (ready? (:tenant command) policy-revision context))) {:status 503}
      (= :catalog route) (catalog/list! (constantly definitions) (partial visible? context) command)
      (= :plan route)
      (if (and (response/plain? review) (= target (:target review)))
        (plan/review! (assoc review :context context :policy-revision policy-revision) command)
        {:status 503})
      (#{:list :inspect} route)
      (inventory/perform! {:actor (assoc context :confirm! confirm! :clock (:clock service)) :request-session sid
                           :rows rows :policy-revision policy-revision :policy-project policy-project} command)
      (#{:create :events :status} route)
      (operations/perform! (assoc service :context context :policy-project policy-project :allow? allow?) command)
      :else {:status 404})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} bind
  "Pass only to the session registry. Supply trusted owner, target, stores
   and installed actions. Resolve the current session under the service
   fence through delivery. Bind display data, decisions and lease probes
   to that same snapshot. Retain policy-project after plan withdrawal."
  [service enabled]
  (when (and (response/plain? service) (fn? (:resolve! service)) (fn? (:clock service))
             (response/plain? (:owner service)) (uuid? (:target service))
             (set? enabled) (every? #{:catalog :plan :list :inspect :create :status :events} enabled))
    (let [route (fn [action]
                  (fn [sid command]
                    (let [answer (serve! service action sid command)]
                      (if (held? (:fence service)) answer {:status 503}))))]
      (zipmap enabled (map route enabled)))))

(comment (bind {} #{}))
