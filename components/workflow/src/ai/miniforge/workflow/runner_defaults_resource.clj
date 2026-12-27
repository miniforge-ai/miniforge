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
(ns ai.miniforge.workflow.runner-defaults-resource
  "The workflow runner's defaults resource and its schema, read once by
   `runner-defaults`. A value that fails the schema fails the read, not a
   run."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.config.interface :as config]
            [ai.miniforge.schema.interface :as schema]
            [ai.miniforge.workflow.messages :as messages]
            [clojure.java.io :as io]
            [slingshot.slingshot :refer [throw+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} defaults-resource
  "Classpath EDN holding the runner defaults."
  "config/workflow/runner/defaults.edn")

(def ^{:stratum 0} defaults-schema
  "Shape of :runner/defaults in `defaults-resource`."
  [:map {:closed false}
   [:max-phases                     {:optional true} :int]
   [:max-redirects                  {:optional true} :int]
   [:max-infra-retries              {:optional true} :int]
   [:max-consecutive-phase-retries  {:optional true} :int]
   [:max-backoff-ms                 {:optional true} :int]
   [:merge-cleanup-grace-ms         {:optional true} pos-int?]
   [:merge-git-stop-grace-ms        {:optional true} nat-int?]
   [:backoff-base-ms                {:optional true} :int]
   [:pause-poll-interval-ms         {:optional true} :int]
   [:governed-time-limit-seconds    {:optional true} pos-int?]
   [:default-workdir                {:optional true} :string]
   [:task-branch-prefix             {:optional true} :string]
   [:default-docker-image           {:optional true} :string]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-defaults
  "The :runner/defaults map in `defaults-resource`, or {} when the
   resource is absent. Throws an :invalid-input anomaly naming each key
   that fails `defaults-schema`, such as a governed run's limit that is
   not a positive whole number of seconds."
  []
  (let [defaults (if (io/resource defaults-resource)
                   (:runner/defaults (config/load-config-resource defaults-resource [:runner/defaults]))
                   {})]
    (when-let [errors (schema/explain defaults-schema defaults)]
      (let [message (messages/system :runner/defaults-invalid {:resource defaults-resource :errors (pr-str errors)})]
        (throw+ (anomaly/anomaly :invalid-input message {:config/resource defaults-resource :config/errors errors})
                message)))
    defaults))

(comment ::runner-defaults-resource)
