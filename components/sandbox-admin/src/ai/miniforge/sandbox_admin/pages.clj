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
(ns ai.miniforge.sandbox-admin.pages
  "Each page: what it reads, what it shows, and what a submitted form does."
  (:require
   [ai.miniforge.sandbox-admin.actions :as actions]
   [ai.miniforge.sandbox-admin.answers :as answers]
   [ai.miniforge.sandbox-admin.client :as client]
   [ai.miniforge.sandbox-admin.request :as request]
   [ai.miniforge.sandbox-admin.schema :as schema]
   [ai.miniforge.sandbox-admin.view.environments :as environments]
   [ai.miniforge.sandbox-admin.view.launch :as launch]
   [ai.miniforge.sandbox-admin.view.operations :as operations]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} listing [{:keys [session query] :as context} _]
  (answers/shown context (client/environments session (:cursor (request/accepted [:map [:cursor {:optional true} schema/Reference]] query)))
         environments/listing))

(defn ^{:stratum 0} catalog [{:keys [session] :as context} _]
  (answers/shown context (client/definitions session) launch/catalog))

(defn ^{:stratum 0} detail [{:keys [session] :as context} {:keys [id]}]
  (answers/shown context (client/environment session id) environments/detail))

(defn ^{:stratum 0} operation [{:keys [session] :as context} {:keys [id]}]
  (answers/shown context (client/operation session id) operations/operation))

(defn ^{:stratum 0} plan! [{:keys [session form] :as context} _]
  (let [answer (actions/plan! session form)]
    (if-let [kind (client/problem answer)]
      (answers/problem context kind {:action "/plans" :fields (dissoc form :csrf)})
      (answers/shown context answer launch/plan))))

(defn ^{:stratum 0} create! [{:keys [session form] :as context} _]
  (answers/started context (actions/create! session form) "/environments" form))
