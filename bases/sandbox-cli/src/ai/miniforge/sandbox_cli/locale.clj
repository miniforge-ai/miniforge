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
(ns ai.miniforge.sandbox-cli.locale
  "Select a user catalog without using external text as a resource path."
  (:require [ai.miniforge.messages.interface :as messages])
  (:import (java.util Locale)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} english
  (messages/load-catalog "config/sandbox-cli/messages/en-US.edn" :sandbox-cli/messages))

(defn ^{:stratum 0} tag? [s]
  (and (string? s) (<= (count s) 64) (re-matches #"[A-Za-z]{2,3}(?:-[A-Za-z0-9]{1,8})*" s)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} select-tag [flag env config host]
  (or (some #(when (tag? %) (.toLanguageTag (Locale/forLanguageTag %))) [flag env config host]) "en-US"))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} translator [flag config]
  (let [tag (select-tag flag (System/getenv "MINIFORGE_LOCALE") config (.toLanguageTag (Locale/getDefault)))
        catalog (get {"en-US" english} tag english)]
    (fn [k] (messages/t (if (contains? @catalog k) catalog english) k))))
