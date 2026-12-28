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
(ns ai.miniforge.job-runner.in-process-config
  "Load the in-process runner's capacity and shutdown settings before it can accept launches."
  (:require
   [ai.miniforge.job-runner.refusal :as refusal]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import [java.io PushbackReader]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource "config/job-runner/in-process.edn")

(def ^{:stratum 0} Settings
  [:and
   [:map {:closed true}
    [:concurrency [:int {:min 1 :max Integer/MAX_VALUE}]]
    [:capacity [:int {:min 2 :max Integer/MAX_VALUE}]]
    [:shutdown-wait-ms [:int {:min 1}]]]
   [:fn {:error/message "capacity must exceed concurrency"}
    (fn [{:keys [capacity concurrency]}] (> capacity concurrency))]])

(defn- ^{:stratum 0} read-settings [source]
  (with-open [reader (PushbackReader. (io/reader source))]
    (let [end (Object.)
          value (edn/read reader)]
      (when (identical? end (edn/read {:eof end} reader)) value))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} settings
  "The validated settings in a single EDN value, or a startup fault."
  [source]
  (try+
    (let [value (read-settings source)]
      (if (m/validate Settings value)
        value
        (refusal/refusal :fault :anomalies.job-runner/invalid-settings {})))
    (catch Object _
      (refusal/on-throw &throw-context
                        (constantly (refusal/refusal :fault :anomalies.job-runner/unreadable-settings {}))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} shipped []
  (settings (io/resource resource)))

(comment
  (shipped))
