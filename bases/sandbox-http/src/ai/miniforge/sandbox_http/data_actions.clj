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
(ns ai.miniforge.sandbox-http.data-actions
  "API surface class 1. Resolve data requests and replay under the operator lock."
  (:require
   [ai.miniforge.sandbox-http.action-publication :as publication]
   [ai.miniforge.sandbox-http.operations :as operations]
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-lifecycle.interface.action-record :as action]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ports [{:keys [fence policy-revision]} actor actions guard]
  (when (response/plain? actions)
    (assoc actions :actor actor :fence fence :policy-revision policy-revision
           :observe-result! (guard (:observe-result! actions)) :disclose! (guard (:disclose! actions))
           :approve! (guard (:approve! actions)) :read! (guard (:read! actions)))))

(defn ^{:stratum 0} admit! [config journal rows {:keys [path] :as request}]
  (let [id (when (string? path) (second (re-matches #"/v1/environments/([a-zA-Z0-9_-]{1,256})/actions/(?:reset|clone)" path)))
        selected (when (vector? rows) (filterv #(= id (str (get-in % [:object :id]))) rows))
        result (when (and selected (<= (count selected) 1))
                 (action/admit! config journal id (first selected) request))]
    (cond
      (uuid? result) {:status 202 :operation-id result}
      :else {:status (case result :invalid 400 :not-found 404 :forbidden 403 :conflict 409 503)})))

(defn ^{:stratum 0} read! [config journal id]
  (action/readable! config journal id))

(defn- ^{:stratum 0} deliver!
  "After a successful local status read only. Confirm the protected result
   independently and require explicit disclosure of every receipt field."
  [{:keys [owner target fence receipt-registry journal]} {:keys [actor disclose!] :as config} reply]
  (let [{:keys [action state environmentId operationId]} (:projection reply)
        id (when (and (= 200 (:status reply)) (= "ready" state) (#{"reset" "clone"} action)
                      (string? environmentId) (string? operationId)) (parse-uuid operationId))
        receipt (when (and id (fn? disclose!) (response/plain? receipt-registry)
                           (identical? fence (:fence receipt-registry)))
                  (action/receipt! config journal id))]
    (when (and receipt (= environmentId (:target receipt)) (= action (name (:action receipt)))
               (= :allow (disclose! actor receipt)))
      (publication/publish! receipt-registry (:session actor) owner target receipt))
    reply))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} perform! [actions service command]
  (let [reply (operations/perform! service command)]
    (if (get-in command [:read :path])
      (deliver! service actions reply)
      reply)))
