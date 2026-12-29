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
(ns ai.miniforge.publish-effect.service-fixtures
  "A document service that knows each write by its key, kept in an atom, and
   the effects of one pipeline attempt that writes to it."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.publish-effect.fixtures :refer [new-directory now target]]
   [ai.miniforge.publish-effect.interface :as publish-effect]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} documents
  "A service whose `target` is at revision 7, with no write since."
  []
  (atom {:revisions {target 7} :applied {} :requests 0}))

(defn- ^{:stratum 0} applied
  "`state` after the service got a write: applied when it has not seen the
   key."
  [state {:operation/keys [key target payload-hash]}]
  (cond-> (update state :requests inc)
    (not (get-in state [:applied key]))
    (-> (update-in [:revisions target] (fnil inc 0))
        (assoc-in [:applied key] payload-hash))))

(defn- ^{:stratum 0} found
  "What the service says of the write with `key`."
  [documents key]
  (if-let [payload-hash (get-in @documents [:applied key])]
    {:operation/status :applied :operation/payload-hash payload-hash}
    {:operation/status :absent}))

(defn- ^{:stratum 0} revision [documents target]
  (some-> (get-in @documents [:revisions target]) str))

(defn ^{:stratum 0} unreachable [& _]
  (throw (ex-info "connection reset" {})))

(defn ^{:stratum 0} silent
  "`service` when it can no longer say what became of a write."
  [service]
  (assoc service :find-operation (constantly (anomaly/anomaly :timeout "no answer in 30 s" {}))))

(defn ^{:stratum 0} refusing
  "`service` when it refuses every write because of `error`."
  [service error]
  (assoc service :write! (constantly {:operation/status :refused :operation/error error})))

(defn ^{:stratum 0} records
  "The states of the attempts that `effects` recorded, sorted."
  [{:keys [directory]}]
  (sort (map :effect/state (fx/list-records directory))))

(defn ^{:stratum 0} status
  "The status that delivering `operation` to `service` ends with."
  [effects service operation]
  (:operation/status (publish-effect/deliver! effects service operation)))

(defn ^{:stratum 0} effects
  "The effects of an attempt that owns its run, in new directories."
  []
  (merge {:directory (new-directory) :clock (constantly now) :owner? (constantly true)}
         (publish-effect/local-authority (new-directory))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} write! [documents operation]
  (swap! documents applied operation)
  {:operation/status :applied})

(defn ^{:stratum 1} losing-answers
  "`service`, whose answer to a write is lost after it applied it."
  [service]
  (update service :write! #(comp unreachable %)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} service
  "How to reach `documents`."
  [documents]
  {:write!         (partial write! documents)
   :find-operation (partial found documents)
   :revision       (partial revision documents)})
