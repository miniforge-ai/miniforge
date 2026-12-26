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
(ns ai.miniforge.sandbox-admin.schema
  "The field shapes shared by v1 responses and submitted forms."
  (:import
   [java.time Instant]
   [java.time.format DateTimeParseException]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Reference [:re #"\A[A-Za-z0-9_-]{1,256}\z"])

(defn- ^{:stratum 0} instant? [text]
  (try (some? (Instant/parse text))
       (catch DateTimeParseException _ false)))

(def ^{:stratum 0} Text "Text with something to read in it." [:re #"(?U)\S"])

(def ^{:stratum 0} Digest [:re #"\A[0-9a-f]{64}\z"])

(def ^{:stratum 0} Cost
  "`amountUsd` is present only for a reported or estimated cost."
  [:map [:status :string] [:amountUsd {:optional true} number?]])

(def ^{:stratum 0} Limits [:map [:cpuMillicores pos-int?] [:memoryMib pos-int?] [:storageMib pos-int?]])

(def ^{:stratum 0} Data [:map [:kind :string] [:profile {:optional true} :string] [:seed {:optional true} int?]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Time [:and :string [:fn instant?]])

(def ^{:stratum 1} Named [:map [:id Reference] [:name :string]])
