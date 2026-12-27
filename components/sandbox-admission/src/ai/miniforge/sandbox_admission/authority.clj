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
(ns ai.miniforge.sandbox-admission.authority
  "Closed inputs to the trusted standalone issuer."
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.sandbox-admission.intent :as intent]
   [malli.core :as m])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Ports
  [:and [:fn intent/plain?]
   [:map {:closed true} [:ledger :any] [:expected [:fn intent/plain?]]
    [:gate [:fn #(instance? java.util.concurrent.Semaphore %)]]
    [:directory [:and :string [:fn #(and (.isAbsolute (java.io.File. ^String %))
                                          (neg? (.indexOf ^String % (int 0))))]]]
    [:clock fn?]]])

(def ^{:stratum 0} Locator
  [:and [:fn intent/plain?] [:map {:closed true} [:tenant :uuid] [:operation-id :uuid] [:target :uuid]]])

(def ^{:stratum 0} Prepared
  [:and [:fn intent/plain?] [:map {:closed true} [:grant-id :uuid] [:operation-id :uuid]]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} schema?
  (m/validator
   [:tuple
    Ports
    [:and [:fn intent/plain?]
     [:map {:closed true} [:context [:and [:fn intent/plain?] intent/Context]]
      [:request [:and [:fn intent/plain?] intent/Request]] [:operation-id :uuid]
      [:policy [:= :allow]] [:target :uuid] [:expires-at [:fn #(instance? Instant %)]]
      [:environment [:and [:fn intent/plain?] environment/Request]]]]]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} valid? [candidate]
  (try (schema? candidate) (catch ClassCastException _ false)))
