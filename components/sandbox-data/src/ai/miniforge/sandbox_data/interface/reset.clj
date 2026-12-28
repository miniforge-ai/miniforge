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
(ns ai.miniforge.sandbox-data.interface.reset
  "API surface class 1. Conditional reset and recovery under a service writer fence."
  (:require
   [ai.miniforge.sandbox-data.dataset :as dataset]
   [ai.miniforge.sandbox-data.delivery :as delivery]
   [ai.miniforge.sandbox-data.reset :as reset]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} request?
  ;; The application increments the revision within the N3 safe JSON integer range.
  (let [max-json-integer 9007199254740991]
    (m/validator [:and [:fn #(and (map? %) (not (record? %)) (not (sorted? %)))]
                  [:map {:closed true}
                   [:ticket :map] [:confirm [:= true]] [:revision [:int {:min 1 :max (dec max-json-integer)}]]]])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} invoke! [ports request plan action call! run!]
  (if (request? request)
    (delivery/invoke! ports (:ticket request) plan action call!
                      (fn [job call!] (run! (reset/bind-request job request) call!)))
    (dataset/unavailable)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} submit!
  "Revoke access and quiesce writers first. Supply the confirmed request,
   pinned ledger and revalidated plan. Check the deadline, fence and separate
   reset permission in authorized? on the full request and at lease handoff.
   Never retry the mutation. Withhold access through reconciliation."
  [ports request plan submit!]
  (invoke! ports request plan :reset submit! reset/submit!))

(defn ^{:stratum 2} reconcile!
  "Keep the same fence. Require current reset and read permissions.
   Supply a fresh authenticated read on the same lease. A match confirms
   only the reference data. On failure keep access closed."
  [ports request plan read!]
  (invoke! ports request plan :read read! reset/reconcile!))
