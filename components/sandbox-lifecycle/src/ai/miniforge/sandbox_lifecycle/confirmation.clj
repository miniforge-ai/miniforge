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
(ns ai.miniforge.sandbox-lifecycle.confirmation
  "Compare authenticated, decoded replies against the closed local create history."
  (:require
   [ai.miniforge.sandbox-lifecycle.page :as page]
   [ai.miniforge.sandbox-lifecycle.start :as start]
   [ai.miniforge.sandbox-lifecycle.verification :as verification]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} id [s]
  (when (and (string? s) (= 36 (count s))) (parse-uuid s)))

(def ^{:stratum 0} create-length
  "The initial create ends at the seventh event. Each reply must add at least one."
  7)

(defn- ^{:stratum 0} frame [scope limit after token entry]
  (when (and (map? entry) (not (sorted? entry)) (not (record? entry))
             (= 2 (count entry)) (contains? entry :cursor) (= token (:cursor entry))
             (bytes? (:body entry)) (<= (alength ^bytes (:body entry)) limit))
    (page/decode scope after (:body entry))))

(defn- ^{:stratum 0} complete [length {:keys [items token]}]
  (when (= length (count items) (count (into #{} (map #(get % "eventId")) items)))
    {"events" items "nextCursor" token}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} advance [scope limit length {:keys [items token seen]} entry]
  (let [after (count items)
        {:strs [events nextCursor]} (frame scope limit after token entry)]
    (if (and (seq events) (<= (+ after (count events)) length)
             (not (contains? seen nextCursor)))
      {:items (into items events) :token nextCursor :seen (conj seen nextCursor)}
      (reduced nil))))

(defn ^{:stratum 1} confirmed? [scope snapshot {:strs [events nextCursor]}]
  (let [{:strs [action state environmentId requestedAt changedAt cursor position operationRevision]} snapshot
        projection {:action action :state state :requestedAt requestedAt :changedAt changedAt :environmentId environmentId}
        first-event (first events)
        {:strs [requestRef intentDigest policyRevision]} (get first-event "payload")
        facts {:tenant (id (get scope "tenantId")) :operation (id (get scope "operationId"))
               :producer (get first-event "producer") :policy policyRevision :digest intentDigest
               :request (id requestRef) :event (id (get first-event "eventId"))}
        attempt (id (get-in events [2 "payload" "attemptRef"]))
        receipt {:operation-id (:operation facts) :environment-id (id environmentId)
                 :generation 1 :outcome :acquired}
        {:strs [verifierRef evidenceRef]} (get-in events [5 "payload"])
        proof {:status :passed :verifier (id verifierRef) :evidence (id evidenceRef)}]
    (and (= create-length position (count events)) (= 5 operationRevision)
         (= cursor nextCursor) (= "ready" state) (not (contains? snapshot "reasonCode"))
         (false? (get snapshot "cancellable"))
         (uuid? attempt) (uuid? (:environment-id receipt)) (start/valid? facts)
         (verification/valid? :observe proof)
         (verification/completed? scope facts attempt receipt proof projection events))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} history
  ([scope limit data] (history scope limit data create-length))
  ([scope limit data length]
   (let [pages (if (bytes? data) [{:cursor nil :body data}] data)
         initial {:items [] :token nil :seen #{}}]
     (when (and (vector? pages) (<= 1 (count pages) length))
       (complete length (reduce (partial advance scope limit length) initial pages))))))
