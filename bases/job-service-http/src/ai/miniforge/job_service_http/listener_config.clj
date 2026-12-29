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
(ns ai.miniforge.job-service-http.listener-config
  "EDN transport limits for the opt-in HTTP listener."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service-http.response :as response]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [malli.core :as m]
   [slingshot.slingshot :refer [throw+ try+]])
  (:import [java.io PushbackReader]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource "config/job-service-http/listener.edn")

(def ^{:stratum 0} Port
  "TCP port. Zero requests an ephemeral port for local or test use."
  [:int {:min 0 :max 65535}])

(def ^{:stratum 0} PositiveInteger [:int {:min 1 :max (dec Integer/MAX_VALUE)}])

(def ^{:stratum 0} HeaderLineBytes
  "Keep HTTP Kit's per-line limit enabled and its aggregate cap at 64 KiB."
  [:int {:min 2 :max 65536}])

(defn- ^{:stratum 0} nonblank? [value] (not (str/blank? value)))

(defn- ^{:stratum 0} one-form [source]
  (with-open [reader (PushbackReader. (io/reader source))]
    (let [end (Object.)
          settings (edn/read reader)]
      (when (identical? end (edn/read {:eof end} reader)) settings))))

(defn ^{:stratum 0} fault [subtype message]
  (anomaly/sub-anomaly :fault subtype (response/t message) {}))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Settings
  [:map {:closed true}
   [:host [:and :string [:fn nonblank?]]]
   [:port Port]
   [:max-body-bytes PositiveInteger]
   [:max-header-line-bytes HeaderLineBytes]
   [:shutdown-wait-ms PositiveInteger]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-settings
  "Read one complete EDN configuration, using the shipped resource when source is nil."
  [source]
  (try+
    (let [settings (one-form (or source (io/resource resource)))]
      (if-let [explanation (m/explain Settings settings)]
        (assoc (fault :anomalies.job-service-http/invalid-listener :config/invalid-listener)
               :anomaly/data {:invalid-fields (into [] (distinct) (map :in (:errors explanation)))})
        settings))
    (catch Error _ (throw+))
    (catch InterruptedException _ (.interrupt (Thread/currentThread)) (throw+))
    (catch Object _
      (fault :anomalies.job-service-http/unreadable-listener :config/unreadable-listener))))

(comment
  (load-settings nil))
