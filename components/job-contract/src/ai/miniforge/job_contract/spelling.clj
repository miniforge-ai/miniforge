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
(ns ai.miniforge.job-contract.spelling
  "How a /v1 value is spelled on the wire. A map key or enum value is a
   kebab-case keyword in EDN and a snake_case string in JSON; an instant
   is a `java.time.Instant` in EDN and an ISO-8601 string in JSON."
  (:require
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.time Instant]
   [java.time.format DateTimeParseException]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ->snake
  "The wire spelling of EDN name `k`."
  [k]
  (str/replace (name k) "-" "_"))

(defn ^{:stratum 0} ->kebab
  "The EDN keyword a canonical snake_case wire name stands for. Any other
   value, including a spelling such as `run-id` or `Run_Id`, comes back
   unchanged, so a closed schema refuses it instead of reading an alias."
  [s]
  (let [canonical-snake #"[a-z][a-z0-9]*(?:_[a-z0-9]+)*"]
    (if (and (string? s) (re-matches canonical-snake s))
      (keyword (str/replace s "_" "-"))
      s)))

(defn ^{:stratum 0} instant?
  [x]
  (instance? Instant x))

(defn ^{:stratum 0} ->instant
  "The instant ISO-8601 string `s` names. Any other value, an impossible
   date included, comes back unchanged, so validation refuses it."
  [s]
  (try+
    (if (string? s) (Instant/parse s) s)
    (catch DateTimeParseException _ s)))
