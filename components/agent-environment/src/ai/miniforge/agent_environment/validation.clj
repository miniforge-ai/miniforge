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
(ns ai.miniforge.agent-environment.validation
  "Boundary validation for the interface: an invalid input is an
   `:invalid-input` anomaly naming the schema it failed, and no receipt."
  (:require
   [ai.miniforge.agent-environment.judge-settings :as judge-settings]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.messages :as msg]
   [ai.miniforge.agent-environment.schema :as schema]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.tenancy.interface :as tenancy]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} provider?
  [x]
  (satisfies? protocol/EnvironmentProvider x))

(defn- ^{:stratum 0} ledger?
  [x]
  (satisfies? ledger/LedgerStore x))

(defn- ^{:stratum 0} invalid
  [schema value]
  (anomaly/sub-anomaly :invalid-input
                       :anomalies.agent-environment/invalid-input
                       (msg/t :anomalies.agent-environment/invalid-input)
                       {:explain (m/explain schema value)}))

(def ^{:stratum 0} Acting tenancy/ActingContext)

(def ^{:stratum 0} MaybeGrant [:maybe grant/ExecutionGrant])

(def ^{:stratum 0} CommandExit "The requester's command exit code; nil when it did not exit." [:maybe :int])

(defn- ^{:stratum 0} file?
  [x]
  (instance? java.io.File x))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} LocalPath
  "A ledger directory or export file: a non-blank path or a File."
  [:or schema/NonBlank [:fn file?]])

(def ^{:stratum 1} LedgerStore [:fn ledger?])

(def ^{:stratum 1} ControllerOptions
  [:and
   [:map
    [:provider [:fn provider?]]
    [:clock fn?]
    [:emit! fn?]
    [:persist! fn?]
    [:ledger [:fn ledger?]]
    [:current-grant {:optional true} fn?]
    [:model-grant-directory {:optional true} schema/NonBlank]
    [:model-authority-pin {:optional true} [:map {:closed true} [:store/id :uuid] [:store/marker-file schema/NonBlank]]]
    [:verify-model-owner-gone! {:optional true} fn?]
    [:claim-ttl-ms {:optional true} pos-int?]
    [:sleep! {:optional true} fn?]
    [:spans! {:optional true} fn?]
    [:judge {:optional true} :map]]
   [:fn (fn [opts]
          (if (:model-grant-directory opts)
            (some? (:model-authority-pin opts))
            (fn? (:current-grant opts))))]])

(def ^{:stratum 1} Controller
  "What `create-controller` returns: its id and the ports every call uses."
  [:map
   [:controller/id :uuid]
   [:controller/provider [:fn provider?]]
   [:controller/clock fn?]
   [:controller/emit! fn?]
   [:controller/persist! fn?]
   [:controller/ledger [:fn ledger?]]
   [:controller/current-grant fn?]
   [:controller/claim-ttl-ms pos-int?]
   [:controller/sleep! fn?]
   [:controller/spans! [:maybe fn?]]
   [:controller/telemetry-failures [:fn #(instance? clojure.lang.IAtom %)]]
   [:controller/judge judge-settings/Settings]])

(defn- ^{:stratum 1} pair-failure
  [[schema value]]
  (when-not (m/validate schema value)
    (invalid schema value)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check
  "Nil when every `schema value` pair validates, else the first failure."
  [& pairs]
  (some pair-failure (partition 2 pairs)))
