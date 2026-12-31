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
(ns ai.miniforge.sandbox-lifecycle.service
  "Protected access to one service-owned operation ledger."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.runtime-signing.interface.protocol :as key]
   [ai.miniforge.sandbox-lifecycle.read :as reader]
   [ai.miniforge.sandbox-lifecycle.recording :as audit]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} translate
  (messages/create-translator "config/sandbox-lifecycle/messages/audit.edn" :sandbox-lifecycle/messages))

(def ^{:private true :stratum 0} ports?
  (m/validator
   [:and [:fn #(and (map? %) (not (record? %)) (not (sorted? %)))]
    [:map {:closed true}
     [:gate [:fn #(instance? Semaphore %)]]
     [:expected [:and :map [:fn #(and (not (sorted? %)) (= :file (:ledger/kind %)))]]]
     [:directory [:and :string [:fn #(and (.isAbsolute (java.io.File. ^String %))
                                          (neg? (.indexOf ^String % (int 0))))]]]
     [:custody [:fn #(satisfies? key/KeyCustody %)]]]]))

(defn- ^{:stratum 0} open [{:keys [directory expected]}]
  (ledger/pin-store (ledger/file-ledger directory) expected))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} protected! [ports f]
  (try+
    (if (and (ports? ports) (.tryAcquire ^Semaphore (:gate ports)))
      (try (f) (finally (.release ^Semaphore (:gate ports))))
      :unavailable)
    (catch java.io.IOException _ :unavailable)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} fetch! [ports context request allowed?]
  (protected! ports #(reader/fetch! (partial open ports) (:custody ports) context request allowed?)))

(defn ^{:stratum 2} change! [ports scope act!]
  (let [result (protected! ports
                           #(anomaly/let-ok [db (open ports)
                                             custody (:custody ports)
                                             row (audit/load! db custody scope)]
                              (act! db custody row)))]
    (if (pos-int? (:ledger/revision result))
      (select-keys result [:ledger/revision])
      (anomaly/anomaly :unavailable (translate :unavailable) {}))))

(defn ^{:stratum 2} with-pinned! [ports f]
  (protected! ports
              #(let [db (open ports)]
                 (if (anomaly/anomaly? db) :unavailable (f db)))))
