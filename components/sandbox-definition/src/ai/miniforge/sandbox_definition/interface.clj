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
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-definition.definition :as definition]
   [ai.miniforge.sandbox-definition.input :as input]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.charset CharacterCodingException)
   (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} translate
  (messages/create-translator "config/sandbox-definition/messages/system.edn" :sandbox-definition/messages))

(defn- ^{:stratum 0} digest [value]
  (try+
    (let [bytes (signing/canonical-bytes value)]
      (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") bytes))))
    (catch CharacterCodingException _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-definition
  "Read a single v1 EDN string within deployment limits for UTF-8 bytes,
   collection depth and lifetime in seconds. Return the normalized definition,
   canonical digest and service order or an invalid-input anomaly."
  [limits text]
  (or (when-let [result (definition/prepare limits (input/parse limits text))]
        (when-let [sha (digest (:definition result))]
          (assoc result :digest sha)))
      (anomaly/anomaly :invalid-input (translate :invalid) {})))
