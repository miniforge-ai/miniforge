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
   [ai.miniforge.sandbox-lifecycle.start :as start]
   [ai.miniforge.sandbox-lifecycle.verification :as verification]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} id [s]
  (when (and (string? s) (= 36 (count s))) (parse-uuid s)))

;------------------------------------------------------------------------------ Layer 1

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
    (and (= 7 position (count events)) (= 5 operationRevision)
         (= cursor nextCursor) (= "ready" state) (not (contains? snapshot "reasonCode"))
         (false? (get snapshot "cancellable"))
         (uuid? attempt) (uuid? (:environment-id receipt)) (start/valid? facts)
         (verification/valid? :observe proof)
         (verification/completed? scope facts attempt receipt proof projection events))))
