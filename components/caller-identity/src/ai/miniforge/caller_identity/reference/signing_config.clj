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
(ns ai.miniforge.caller-identity.reference.signing-config
  "How far a signed request's timestamp may be from the service's clock, read from
   `config/caller-identity/signed-requests.edn`."
  (:require
   [ai.miniforge.caller-identity.reference.edn :as reference-edn]
   [ai.miniforge.caller-identity.refusal :as refusal]
   [malli.core :as m]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} config-resource "config/caller-identity/signed-requests.edn")

(def ^{:stratum 0} default-max-skew-seconds
  "The skew allowed when the config leaves it out. The active value comes from
   `:max-skew-seconds` in `config-resource`."
  300)

(def ^{:stratum 0} max-allowed-skew-seconds
  "The largest skew the config may set (one hour). A wider window lets a captured request
   be sent again for longer, with no clock it would help."
  3600)

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Settings
  [:map {:closed true}
   [:max-skew-seconds {:optional true} [:int {:min 1 :max max-allowed-skew-seconds}]]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} settings
  "The settings under `:caller-identity/signed-requests` in the EDN `source`, the skew
   defaulting to `default-max-skew-seconds`; else the config's fault."
  [source]
  (let [found (try+ (if-let [[config] (reference-edn/read-form source)]
                      (:caller-identity/signed-requests config)
                      ::unreadable)
                    (catch Error _ (throw+))
                    (catch InterruptedException _ (.interrupt (Thread/currentThread)) (throw+))
                    (catch Object _ ::unreadable))]
    (cond
      (= ::unreadable found)
      (refusal/refusal :fault :anomalies.caller-identity/unreadable-signing-config {:source (str source)})
      (not (m/validate Settings found))
      (refusal/refusal :fault :anomalies.caller-identity/invalid-signing-config {})
      :else (merge {:max-skew-seconds default-max-skew-seconds} found))))

(comment
  (settings (java.io.StringReader. "{:caller-identity/signed-requests {}}")))
