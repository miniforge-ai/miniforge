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
(ns ai.miniforge.sandbox-lifecycle.inspection
  "N5 standalone inspection. Fence references are visible only to the live holder."
  (:require
   [clojure.string :as str]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [value]
  (and (map? value) (not (sorted? value)) (not (record? value))))

(def ^{:private true :stratum 0} lease?
  (m/validator
   [:map {:closed true}
    [:lease/tenant-id :uuid] [:lease/run-id :uuid] [:lease/task-id :uuid]
    [:lease/environment-uid [:and :string [:fn (complement str/blank?)]]]
    [:lease/generation [:int {:min 1 :max 9007199254740991}]]]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} permission [id actor row]
  (when (and (string? id) (plain? actor) (plain? row))
    (let [{:keys [object revision]} row
          {:keys [principal checker snapshot]} actor]
      (when (and (plain? object) (plain? principal) (plain? snapshot)
                 (uuid? (:id object)) (= id (str (:id object))) (= :sandbox/environment (:kind object))
                 (uuid? (:project object)) (uuid? (:principal/id principal))
                 (uuid? (:tenant object)) (= (:tenant object) (:tenant snapshot) (:principal/tenant-id principal))
                 (nat-int? revision) (<= revision 9007199254740991))
        (if (fn? checker)
          (try+ (checker snapshot principal :sandbox/read object)
                (catch java.io.IOException _ :indeterminate))
          :indeterminate)))))

(defn ^{:stratum 1} binding-status [{:keys [session principal clock confirm!]}
                                   {:keys [object holder lease lease-id] :as row}]
  (if (and (uuid? session) (= session (:session row)) (= holder (:principal/id principal))
           (string? lease-id) (re-matches #"\A[A-Za-z0-9_-]{1,256}\z" lease-id)
           (plain? lease) (lease? lease) (= (:tenant object) (:lease/tenant-id lease)))
    (if (and (fn? clock) (fn? confirm!))
      (try+
        (let [current (confirm! object)
              active (when (plain? current) (:active current))
              deadline (when (plain? active) (:environment/expires-at active))
              now (clock)]
          (cond
            (or (= :indeterminate current) (not (instance? Instant now))) :unavailable
            (and (instance? Instant deadline) (.isBefore ^Instant now ^Instant deadline)
                 (plain? (:environment/lease active))
                 (= active {:environment/lease lease :environment/expires-at deadline})
                 (= current {:id (:id object) :holder holder :session session :lease-id lease-id :active active})) :matched
            :else :conflict))
        (catch java.io.IOException _ :unavailable))
      :unavailable)
    :conflict))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} inspect [id actor row]
  (case (permission id actor row)
    :allow (cond-> {:environmentId id :revision (:revision row)}
             (= :matched (binding-status actor row))
             (assoc :leaseId (:lease-id row) :leaseGeneration (get-in row [:lease :lease/generation])))
    :indeterminate :unavailable
    :not-found))
