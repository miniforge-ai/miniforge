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
  "Each page: what it reads and what it shows."
  (:require
   [ai.miniforge.sandbox-admin.answers :as answers]
   [ai.miniforge.sandbox-admin.client :as client]
   [ai.miniforge.sandbox-admin.request :as request]
   [ai.miniforge.sandbox-admin.schema :as schema]
   [ai.miniforge.sandbox-admin.view.environments :as environments]
   [ai.miniforge.sandbox-admin.view.operations :as operations]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} listing [{:keys [session query] :as context} _]
  (answers/shown context (client/environments session (:cursor (request/accepted [:map [:cursor {:optional true} schema/Reference]] query)))
         environments/listing))

(defn ^{:stratum 0} detail [{:keys [session] :as context} {:keys [id]}]
  (answers/shown context (client/environment session id) environments/detail))

(defn ^{:stratum 0} operation [{:keys [session] :as context} {:keys [id]}]
  (answers/shown context (client/operation session id) operations/operation))
