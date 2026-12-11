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
(ns ai.miniforge.latency.config
  "The shipped latency buckets, read from `buckets.edn` and checked once."
  (:require
   [ai.miniforge.latency.schema :as schema]
   [ai.miniforge.messages.interface :as messages]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [malli.core :as m]
   [malli.error :as me]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource "config/latency/buckets.edn")

(def ^{:stratum 0} t (messages/create-translator "config/latency/messages/system.edn" :latency/messages))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checked
  "`config` when it conforms to `Config`; else throws, naming each failing key and why, in full whatever
   print limits the caller has bound."
  [config]
  (if (m/validate schema/Config config)
    config
    (let [errors (me/humanize (m/explain schema/Config config))
          named (binding [*print-namespace-maps* false *print-length* nil *print-level* nil *print-meta* false]
                  (pr-str errors))]
      (throw (ex-info (t :latency/invalid-config {:errors named}) {:resource resource :errors errors})))))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} shipped
  (delay (checked (edn/read-string (slurp (io/resource resource))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  @shipped
  :rcf)
