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
   [ai.miniforge.sandbox-admin.view.operations :as operations]
   [clojure.set :as set]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} confirmation [context env verb hidden]
  {:status (if (:error context) 400 200) :body (operations/confirm context verb env hidden)})

(defn- ^{:stratum 0} refusal
  "Why `verb` cannot be confirmed for `env` now, or nil."
  [env verb]
  (or (client/problem env) (when-not (contains? (:actions env) verb) :problem/forbidden)))

(defn ^{:stratum 0} listing [{:keys [session query] :as context} _]
  (answers/shown context (client/environments session (:cursor (request/accepted [:map [:cursor {:optional true} schema/Reference]] query)))
                 environments/listing))

(defn ^{:stratum 0} catalog [{:keys [session] :as context} _]
  (answers/shown context (client/definitions session) launch/catalog))

(defn ^{:stratum 0} detail [{:keys [session] :as context} {:keys [id]}]
  (answers/shown context (client/environment session id)
                 #(environments/detail %1 (update %2 :actions set/intersection (get-in %1 [:scope :operations])))))

(defn ^{:stratum 0} operation [{:keys [session] :as context} {:keys [id]}]
  (answers/shown context (client/operation session id) operations/operation))

(defn ^{:stratum 0} plan! [{:keys [session form] :as context} _]
  (answers/submitted context (actions/plan! session form) "/plans" form #(answers/shown context % launch/plan)))

(defn ^{:stratum 0} create! [{:keys [session form] :as context} _]
  (answers/submitted context (actions/create! session form) "/environments" form))

(defn ^{:stratum 0} cancel! [{:keys [session form] :as context} {:keys [id]}]
  (answers/submitted context (actions/cancel! session id form) (str "/operations/" id "/cancel") form))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} confirm
  "The confirmation for a verb the service lists for this caller now."
  [{:keys [session new-key query preview-minutes] :as context} {:keys [id verb]}]
  (let [env (client/environment session id)
        preview (some #{(:preview query)} (map :previewId (:previews env)))]
    (cond
      (refusal env verb) (answers/problem context (refusal env verb))
      (and (= "revoke-preview" verb) (nil? preview)) (answers/problem context :problem/not-found)
      :else (confirmation context env verb (cond-> (actions/reviewed verb env (new-key) (:max preview-minutes))
                                             (= "revoke-preview" verb) (assoc :previewId preview))))))

(defn ^{:stratum 1} act!
  "Send a confirmed verb. The environment is read only to show the form again:
   a repeated release must reach the service even when the first one worked."
  [{:keys [session form preview-minutes] :as context} {:keys [id verb]}]
  (if-let [error (actions/input-error verb form)]
    (let [env (client/environment session id)]
      (if-let [kind (refusal env verb)]
        (answers/problem context kind)
        (confirmation (assoc context :error error) env verb
                      (cond-> (dissoc form :csrf :confirmName :lifetimeMinutes)
                        (= "preview" verb) (assoc :maxMinutes (:max preview-minutes))))))
    (answers/submitted context (actions/act! session id verb form) (str "/environments/" id "/" verb) form)))
