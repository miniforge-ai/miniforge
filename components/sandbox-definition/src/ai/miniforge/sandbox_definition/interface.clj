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
(ns ai.miniforge.sandbox-definition.interface
  "Data-only Sandbox definitions for the opt-in environment project."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-definition.core :as core]
   [ai.miniforge.sandbox-definition.input :as input]
   [ai.miniforge.sandbox-definition.schema :as schema]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} valid? (m/validator schema/Definition))

(def ^{:private true :stratum 0} supported? (m/validator schema/Target))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-definition
  "Read a single v1 EDN string within deployment limits for UTF-8 bytes,
   collection depth and lifetime in seconds. Return the normalized definition,
   canonical digest and service order or an invalid-input anomaly."
  [limits text]
  (let [form (input/parse limits text)]
    (if (valid? form)
      (core/read-definition limits form)
      (core/refusal :invalid))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolve-plan
  "Pin trusted catalog content and verified requirements for a definition string.
   The caller supplies current policy and provider observations. Never accept
   target or catalog data from the definition author. Supply the approved
   digest for a mandatory match on replay. Live preflight is still required."
  ([limits text catalog target]
   (anomaly/let-ok [parsed (read-definition limits text)]
     (if (supported? target)
       (core/resolve-plan parsed catalog target)
       (core/refusal :unsupported))))
  ([limits text catalog target approved-digest]
   (anomaly/let-ok [result (resolve-plan limits text catalog target)]
     (core/approved result approved-digest))))

(comment
  (read-definition {:bytes 64 :depth 3 :lifetime-seconds 30} "{}"))
