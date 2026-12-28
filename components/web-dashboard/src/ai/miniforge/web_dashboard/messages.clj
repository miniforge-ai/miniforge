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
(ns ai.miniforge.web-dashboard.messages
  "Component-level message catalog for web-dashboard.
   Delegates to the shared messages component."
  (:require [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private catalog
  (messages/load-catalog "config/web-dashboard/messages/en-US.edn"
                         :web-dashboard/messages))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} t
  "Look up a web-dashboard message by key, with optional param substitution."
  ([k] (messages/t catalog k))
  ([k params] (messages/t catalog k params)))

(defn ^{:stratum 1} all-as-json-map
  "Return the full catalog with keyword keys flattened to ns/name strings,
   suitable for direct JSON serialization into the page's message block."
  []
  (into {}
        (map (fn [[k v]]
               [(subs (str k) 1) v]))
        (messages/all catalog)))
