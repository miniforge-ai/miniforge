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
(ns ai.miniforge.sandbox-http.cancellation
  "API surface class 1. Bind local control and replay to the enrolled session."
  (:require
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} actor [context callbacks guard]
  (when (response/plain? callbacks)
    (let [policy (get-in context [:snapshot :mapping-revision])
          control! (guard (:control! callbacks))]
      {:tenant (get-in context [:principal :principal/tenant-id]) :principal (get-in context [:principal :principal/id])
       :caller (:caller context) :session (:session context) :clock (:clock context)
       :read! (guard (:read! callbacks))
       :control! (when control!
                   (fn [id view]
                     (let [decision (control! id view)]
                       (when (or (= :deny decision) (= policy (:policy-revision decision)))
                         decision))))})))

(defn ^{:stratum 0} accept! [service actor request]
  (let [result (when actor (cancel/request! service actor request))]
    (if (uuid? result)
      {:status 202 :operation-id result}
      {:status (case result :not-found 404 :forbidden 403 :conflict 409 :invalid 400 503)})))

(defn ^{:stratum 0} readable! [service actor read-action! id]
  (let [other (if actor (cancel/readable! service actor id) :not-found)]
    (if (and (= :not-found other) read-action!) (read-action! id) other)))
