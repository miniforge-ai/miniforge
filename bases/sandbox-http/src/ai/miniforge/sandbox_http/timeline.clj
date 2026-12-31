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
(ns ai.miniforge.sandbox-http.timeline
  "API surface class 1. Internal adapter for authenticated local activity reads."
  (:require
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-lifecycle.interface.activity :as activity]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} target [{:keys [path version cursor response-limit] :as read}]
  (when (and (= "1.0" version) (string? path)
             (every? #{:path :version :cursor :response-limit} (keys read))
             (or (not (contains? read :cursor)) (string? cursor))
             (or (not (contains? read :response-limit)) (pos-int? response-limit)))
    (second (re-matches #"/v1/environments/([a-zA-Z0-9_-]{1,256})/events" path))))

(defn- ^{:stratum 0} current? [{:keys [principal caller snapshot session] :as context} command]
  (and (every? response/plain? [context command snapshot principal])
       (= 4 (count command)) (= :human (:principal/kind principal))
       (uuid? session) (pos-int? (:revision snapshot)) (pos-int? (:mapping-revision snapshot))
       (uuid? (:principal command)) (= (:principal command) (:principal/id principal))
       (uuid? (:tenant command)) (= (:tenant command) (:tenant snapshot) (:principal/tenant-id principal))
       (string? caller) (= caller (:caller command))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} scope-for [epoch {:keys [snapshot session] :as context} command env]
  (when (and (current? context command) (string? epoch) (re-matches #"[A-Za-z0-9_-]{1,256}" epoch))
    (assoc (select-keys command [:principal :tenant :caller])
           :session session :environment env
           :authorization (hash/content-hash [:sandbox/activity epoch session (:revision snapshot) (:mapping-revision snapshot)]))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} page!
  "Supply an authenticated local read and its current context under the service lock."
  [epoch context ports command]
  (let [read (when (response/plain? command) (:read command))
        id (when (response/plain? read) (target read))
        env (when id (parse-uuid id))
        scope (when (and env (response/plain? context)) (scope-for epoch context command env))]
    (cond
      (nil? id) {:status 400}
      (not= id (str env)) {:status 404}
      (not (and scope (response/plain? ports))) {:status 503}
      :else
      (let [result (activity/read! ports scope (:cursor read) (:limit ports))]
        (case result
          :invalid {:status 400}
          :not-found {:status 404}
          :unavailable {:status 503}
          {:status 200 :projection result})))))

(comment (page! nil {} {} {}))
