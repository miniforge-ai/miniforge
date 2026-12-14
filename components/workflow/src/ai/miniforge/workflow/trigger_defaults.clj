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
(ns ai.miniforge.workflow.trigger-defaults
  "Configuration-as-data for event triggers. The values live in
   config/workflow/trigger/defaults.edn under :trigger/defaults; the defs
   here are the fallbacks when that resource is absent. A resource that is
   not an EDN map holding :trigger/defaults, or fails defaults-schema,
   refuses the trigger."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.config.interface :as config]
            [ai.miniforge.workflow.messages :as messages]
            [clojure.java.io :as io]
            [malli.core :as m]
            [malli.error :as me]
            [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} defaults-resource
  "Classpath EDN holding the trigger defaults."
  "config/workflow/trigger/defaults.edn")

(def ^{:stratum 0} defaults-schema
  "Shape of :trigger/defaults in defaults-resource."
  [:map {:closed true}
   [:run-stop-timeout-ms {:optional true} pos-int?]])

(def ^{:stratum 0} default-run-stop-timeout-ms
  "Fallback stop wait for a trigger's runs (20 s). A cancelled run still
   releases its worktree or capsule and closes its artifact store, whose
   close waits up to 10 s; the intake's own 5 s stop plus this stays
   under the 30 s Kubernetes gives a pod between SIGTERM and SIGKILL."
  20000)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-resource
  "The :trigger/defaults value in defaults-resource, or {} when the
   resource is absent. Throws an :invalid-input anomaly naming the parse
   error when it is present but not an EDN map holding :trigger/defaults."
  []
  (if (io/resource defaults-resource)
    (try+ (:trigger/defaults (config/load-config-resource defaults-resource [:trigger/defaults]))
          (catch [:config/resource defaults-resource] _
            (let [t (:throwable &throw-context)
                  reason (ex-message (or (ex-cause t) t))
                  message (messages/system :trigger/defaults-unreadable {:resource defaults-resource :reason reason})]
              (throw+ (anomaly/anomaly :invalid-input message {:config/resource defaults-resource}) message))))
    {}))

(defn ^{:stratum 1} run-stop-timeout-ms
  "How long stopping a trigger waits for its cancelled runs to end."
  [defaults]
  (get defaults :run-stop-timeout-ms default-run-stop-timeout-ms))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-defaults
  "The :trigger/defaults map from read-resource, or `defaults` when
   given; {} when the resource is absent, so the fallbacks apply. Throws
   an :invalid-input anomaly naming each key that fails defaults-schema."
  ([] (load-defaults (read-resource)))
  ([defaults]
   (when-let [errors (me/humanize (m/explain defaults-schema defaults))]
     (let [listed (binding [*print-namespace-maps* false] (pr-str errors))
           message (messages/system :trigger/defaults-invalid {:resource defaults-resource :errors listed})]
       (throw+ (anomaly/anomaly :invalid-input message {:config/resource defaults-resource :config/errors errors})
               message)))
   defaults))
