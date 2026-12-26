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
(ns ai.miniforge.ledger-store.validation
  "Boundary validation for the interface: an invalid input is an
   `:invalid-input` anomaly naming the schema it failed."
  (:require
   [ai.miniforge.ledger-store.interface.protocol :as protocol]
   [ai.miniforge.ledger-store.refusal :as refusal]
   [clojure.string :as str]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} same-row? [expected stored]
  ;; A nested sorted collection may reject a lookup using an unrelated key type.
  ;; Use plain try under rule 211 because ledger-store has no Slingshot dependency.
  (try
    (and (= expected stored) (= stored expected))
    (catch ClassCastException _ false)
    (catch IllegalArgumentException _ false)))

(defn- ^{:stratum 0} store? [x] (satisfies? protocol/LedgerStore x))

(defn- ^{:stratum 0} file? [x] (instance? java.io.File x))

(defn- ^{:stratum 0} non-blank? [x] (not (str/blank? x)))

(def ^{:stratum 0} Placement
  "A predicate over `{:ledger/key :ledger/entry}`, true for an entry a
   reader would not read under that key."
  fn?)

(defn- ^{:stratum 0} pair-failure
  [[schema value]]
  (when-not (m/validate schema value)
    (refusal/reason-anomaly :anomalies.agent-environment/invalid-input {:explain (m/explain schema value)})))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} LocalPath
  "A ledger directory or export file: a non-blank path or a File."
  [:or [:and :string [:fn non-blank?]] [:fn file?]])

(def ^{:stratum 1} LedgerStore [:fn store?])

(defn ^{:stratum 1} check
  "Nil when every `schema value` pair validates, else the first failure."
  [& pairs]
  (some pair-failure (partition 2 pairs)))
