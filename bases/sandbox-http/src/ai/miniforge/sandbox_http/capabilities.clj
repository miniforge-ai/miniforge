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
(ns ai.miniforge.sandbox-http.capabilities
  "API surface class 1. Offer only the current local service routes."
  (:require
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-lifecycle.interface.discovery :as discovery]
   [cheshire.core :as json])
  (:import (java.nio.file Path)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} registered? [routes profiles]
  (and (response/plain? routes)
       (every? #{:catalog :plan :list :inspect :activity :reset :clone :cancel :create :status :events} (keys routes))
       (every? fn? (vals routes))
       (vector? profiles) (<= (count profiles) 2)
       (every? #{:isolation/shared-kernel :isolation/dedicated-kernel} profiles)
       (or (not (contains? routes :cancel)) (and (contains? routes :status) (contains? routes :events)))
       (or (not (contains? routes :plan)) (seq profiles))
       (or (not-any? #(contains? routes %) [:create :reset :clone])
           (and (seq profiles) (contains? routes :status) (contains? routes :events)))))

(defn- ^{:stratum 0} offer [{:keys [owner target profiles routes]}]
  (let [{:identity/keys [tenant principal]} owner
        pins {:operator (str (:principal/id principal)) :tenant (str (:tenant/id tenant)) :target (:id target)}
        doc {"apiVersion" "1.0" "sandboxEventVersions" ["1.0"]
             "target" {"mode" "local" "id" (:id target) "name" (:name target)}
             "tenant" {"id" (:tenant pins) "name" (:tenant/display-name tenant)}
             "operator" {"id" (:operator pins) "name" (:principal/display-name principal)}
             "operations" (mapv name (sort (keys routes)))
             "isolationProfiles" (mapv name profiles)}]
    (when (and (uuid? (:principal/id principal)) (= :human (:principal/kind principal))
               (uuid? (:tenant/id tenant)) (= :operator (:tenant/kind tenant))
               (= (:tenant/id tenant) (:principal/tenant-id principal))
               (every? #(and (string? %) (<= 1 (count %) 256))
                       [(:id target) (:name target) (:tenant/display-name tenant) (:principal/display-name principal)]))
      (discovery/negotiate pins :capabilities nil 8192 (.getBytes ^String (json/generate-string doc) "UTF-8")))))

(defn ^{:stratum 0} operation [{:keys [read mutation]}]
  (cond
    (or (= read {:path "/v1/definitions"}) (= read {:path "/v1/definitions" :version "1.0"})) :catalog
    (or (= read {:path "/v1/environments"}) (= read {:path "/v1/environments" :version "1.0"})) :list
    (and (= 2 (count read)) (= "1.0" (:version read)) (string? (:path read))
         (re-matches #"/v1/environments/[a-zA-Z0-9_-]{1,256}" (:path read))) :inspect
    (and (= "1.0" (:version read)) (string? (:path read))
         (re-matches #"/v1/environments/[a-zA-Z0-9_-]{1,256}/events" (:path read))) :activity
    (and (string? (:path mutation)) (re-matches #"/v1/environments/[a-zA-Z0-9_-]{1,256}/actions/reset" (:path mutation))) :reset
    (and (string? (:path mutation)) (re-matches #"/v1/environments/[a-zA-Z0-9_-]{1,256}/actions/clone" (:path mutation))) :clone
    (and (string? (:path mutation)) (re-matches #"/v1/operations/[a-f0-9-]{36}/cancel" (:path mutation))) :cancel
    (= "/v1/plans" (:path mutation)) :plan
    (= "/v1/environments" (:path mutation)) :create
    (and (string? (:path read)) (= "1.0" (:version read)))
    (when-let [[_ suffix] (re-matches #"/v1/operations/[a-f0-9-]{36}(/events)?" (:path read))]
      (if suffix :events :status))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} dispatch! [{:keys [owner current? routes]} doc command]
  (let [read (:read command)]
    (cond
      (or (not= (:principal command) (get-in owner [:identity/principal :principal/id]))
          (not= (:tenant command) (get-in owner [:identity/tenant :tenant/id]))
          (not= (:caller command) (:identity/caller owner))
          (not (true? (current? owner)))) {:status 401}
      (not= 4 (count command)) {:status 400}
      (or (= read {:path "/v1/capabilities"}) (= read {:path "/v1/capabilities" :version "1.0"}))
      {:status 200 :projection doc}
      :else (if-let [run! (get routes (operation command))]
              (run! command)
              {:status 404}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} settings
  "Build fresh handler settings inside the authority lock on each request.
   Supply a trusted enrollment, credential path, target, current session
   predicate and installed routes. Advertise only qualified profiles.
   Every route must check its own object and effect authority."
  [config]
  (when (response/plain? config)
    (let [{:keys [owner path target current? profiles routes]} config]
      (when (and (response/plain? owner) (response/plain? (:identity/tenant owner))
                 (response/plain? (:identity/principal owner))
                 (instance? Path path) (fn? current?) (response/plain? target)
                 (registered? routes profiles))
        (when-let [doc (offer config)]
          {:owner owner :path path :perform! #(dispatch! config doc %)})))))
