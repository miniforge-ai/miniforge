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
(ns ai.miniforge.sandbox-admin.wire
  "Calls the Sandbox v1 API through the session's `request!` port and sorts
   each answer into a checked body or a problem the pages can explain."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [malli.core :as m]
   [malli.transform :as mt]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} status->problem
  {400 :problem/invalid 401 :problem/signed-out 403 :problem/forbidden 404 :problem/not-found
   406 :problem/incompatible 409 :problem/conflict 422 :problem/unsatisfied 503 :problem/unavailable})

(def ^{:private true :stratum 0} event-version "1.0")

(def ^{:private true :stratum 0} Recorded [:map [:operationId :uuid]])

(defn- ^{:stratum 0} checked
  "`body` as `shape` types it. Fields `shape` does not list are dropped, so a
   service field can never be taken for the portal's own `:problem`."
  [shape body]
  (let [value (m/decode shape body (mt/transformer mt/strip-extra-keys-transformer mt/json-transformer))]
    (if (m/validate shape value) value {:problem :problem/incompatible})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} answered
  "A 2xx body checked against `shape`; else its problem, with the operation the
   service recorded for the failure if it names one. Any status not listed is
   unavailable: it says nothing about whether the request took effect."
  [shape {:keys [status body] :as response}]
  (cond
    (or (anomaly/anomaly? response) (not (int? status))) {:problem :problem/offline}
    (<= 200 status 299) (checked shape body)
    :else (assoc (select-keys (checked Recorded body) [:operationId])
                 :problem (get status->problem status :problem/unavailable))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} fetch [{:keys [request!]} path shape]
  (answered shape (request! {:method :get :path path :headers {"Sandbox-Event-Version" event-version}})))

(defn ^{:stratum 2} submit! [{:keys [request!]} path shape idempotency-key body]
  (answered shape (request! {:method :post :path path
                             :headers {"Idempotency-Key" idempotency-key}
                             :body (assoc body :version "1.0")})))
