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
(ns ai.miniforge.sandbox-admin.rules
  "The N5 rules the test service keeps: project scope, uniform 404s,
   revisions and leases."
  (:require
   [ai.miniforge.sandbox-admin.samples :as samples]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} answer [status body] {:status status :body body})

(defn ^{:stratum 0} operation-id [n] (format "00000000-0000-4000-8000-%012d" n))

(def ^{:stratum 0} fenced #{"reset" "clone" "preview"})

(defn ^{:stratum 0} store
  "A service holding `environments`, a caller who may use project Apollo, and
   one environment that caller may not see."
  [& environments]
  (atom {:environments (into {"env-hidden" (assoc samples/environment :environmentId "env-hidden" :name "secret-name" :project samples/hidden-project)}
                             (map (juxt :environmentId identity)) environments)
         :operations {} :owners {} :seen {} :calls [] :projects #{"p-apollo"} :plan samples/plan
         :capabilities {:apiVersion "1.0" :sandboxEventVersions ["1.0"]
                        :operations ["catalog" "list" "inspect" "status" "plan" "create" "reset" "clone" "preview" "revoke-preview" "destroy" "cancel"]
                        :target {:id "local-1" :name "test-target" :mode "local"} :tenant {:id "t-1" :name "Test tenant"} :operator {:id "u-ada" :name "Ada"}}}))

(defn ^{:stratum 0} visible [{:keys [environments projects]} id]
  (let [env (get environments id)]
    (when (contains? projects (get-in env [:project :id])) env)))

(defn ^{:stratum 0} operation
  "The operation, unless a project this caller may not use owns it."
  [{:keys [operations owners projects]} id]
  (when (contains? projects (get owners id)) (get operations id)))

(defn ^{:stratum 0} verb-applied
  "What `verb` changes on environment `id`. A clone leaves its source alone."
  [state id verb {:keys [previewId]}]
  (cond-> state
    (not= "clone" verb) (update-in [:environments id :revision] inc)
    (= "revoke-preview" verb)
    (update-in [:environments id :previews] (partial mapv #(cond-> % (= previewId (:previewId %)) (assoc :status "withdrawn"))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} admit
  "Record an operation on `environment-id`, owned by `project`, and answer 202
   with it. The owner outlives the environment."
  [state action project environment-id]
  (let [id (operation-id (inc (count (:operations state))))
        op (cond-> {:operationId id :operationRevision 1 :action action :state "admitted" :requestedAt samples/now :changedAt samples/now
                    :cancellable (not (#{"cancel" "revoke-preview" "destroy"} action))}
             environment-id (assoc :environmentId environment-id))]
    [(-> state (assoc-in [:operations id] op) (assoc-in [:owners id] project)) (answer 202 {:operationId id})]))

(defn ^{:stratum 1} change-problem
  "Why `verb` cannot act on `env`, or nil. A target outside what the
   environment lists looks missing, before any conflict is revealed."
  [env verb {:keys [expectedRevision leaseId leaseGeneration arguments]}]
  (cond
    (nil? env) (answer 404 {})
    (not-any? #{verb} (:actions env)) (answer 403 {})
    (and (= "clone" verb) (not-any? #{(:destinationProject arguments)} (map :id (:cloneDestinations env)))) (answer 404 {})
    (and (= "revoke-preview" verb) (not-any? #{(:previewId arguments)} (map :previewId (:previews env)))) (answer 404 {})
    (not= expectedRevision (:revision env)) (answer 409 {})
    (and (fenced verb) (not= [leaseId leaseGeneration] [(:leaseId env) (:leaseGeneration env)])) (answer 409 {})))
