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
(ns ai.miniforge.config.profile-settings
  "load-profile's settings, `path`, checked against `Settings` when they
   are first read.

   Layer 0: Path and schema
   Layer 1: Check
   Layer 2: Settings"
  (:require
   [ai.miniforge.config.messages :as messages]
   [ai.miniforge.config.resource :as resource]
   [malli.core :as m]
   [malli.error :as me]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} path
  "Classpath resource holding load-profile's settings."
  "config/config/profile.edn")

(def ^{:stratum 0} Settings
  "Every key is required. :read-timeout-ms bounds the profile read, a
   positive whole number of milliseconds."
  [:map [:read-timeout-ms [:int {:min 1}]]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checked
  "SETTINGS, a parsed `path`, when it matches `Settings`. Otherwise
   throws an ex-info whose text names the file and each key's error, as
   `resource/load-config-resource` does for a missing key, so a bad bound
   fails where it is read and not as the profile read's timed wait.

   It throws, where load-profile returns :timeout and :unavailable as
   anomalies: a bad shipped resource is a packaging fault, which the
   other config schemas checked at load also throw for, while a stalled
   or interrupted read is a runtime condition."
  [settings]
  (if (m/validate Settings settings)
    settings
    (let [errors (me/humanize (m/explain Settings settings))]
      (throw (ex-info (messages/t :profile/settings-invalid {:path path :errors (pr-str errors)})
                      {:config/resource path :config/errors errors})))))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} settings
  "load-profile's settings, read from `path` and `checked` on first use."
  (delay (checked (resource/load-config-resource path))))
