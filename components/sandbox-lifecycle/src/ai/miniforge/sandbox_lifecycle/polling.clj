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
(ns ai.miniforge.sandbox-lifecycle.polling
  "Closed local operation replies. Never follow a response URL."
  (:require
   [ai.miniforge.sandbox-lifecycle.document :as document]
   [ai.miniforge.sandbox-lifecycle.projection :as projection]
   [clojure.set :as set]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} display
  {"environmentId" :environmentId "state" :state "action" :action "reasonCode" :reasonCode
   "requestedAt" :requestedAt "changedAt" :changedAt})

(def ^{:private true :stratum 0} metadata?
  (let [ordinal [:int {:min 0 :max 9007199254740991}]]
    (m/validator
     [:map {:closed true}
      ["operationId" :string] ["operationRevision" ordinal] ["cancellable" :boolean]
      ["eventsUrl" :string] ["cursor" [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]]]
      ["position" ordinal]])))

(defn ^{:stratum 0} decode [limit data]
  (when (and (pos-int? limit) (bytes? data) (<= (alength ^bytes data) limit))
    (try+ (document/read-object data)
          (catch Exception _ nil))))

(defn ^{:stratum 0} reference? [body]
  (let [s (get body "operationId")]
    (and (string? s) (= 36 (count s)) (= s (str (parse-uuid s)))
         (= body {"operationId" s "operationUrl" (str "/v1/operations/" s)}))))

(defn ^{:stratum 0} expired? [id body]
  (let [first-position (get body "oldestAvailable")]
    (and (pos-int? first-position) (<= 2 first-position 9007199254740991)
         (= body {"operationUrl" (str "/v1/operations/" id) "oldestAvailable" first-position}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} snapshot? [id body]
  (let [view (select-keys body (keys display))]
    (and (= (get body "operationId") (str id))
         (= (get body "eventsUrl") (str "/v1/operations/" id "/events"))
         (metadata? (apply dissoc body (keys display)))
         (contains? view "action")
         (projection/valid? (set/rename-keys view display)))))
