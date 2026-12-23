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
(ns ai.miniforge.job-store.refusal
  "Anomalies the job store returns. The subtype names the reason and keys
   the message."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]
   [malli.core :as m]
   [malli.error :as me]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  (messages/create-translator "config/job-store/messages/system.edn" :job-store/messages))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} refusal
  [type subtype data]
  (anomaly/sub-anomaly type subtype (t subtype) data))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invalid
  "An :invalid-input refusal saying why `value` is not a `schema` value, or
   nil when it is one."
  [schema value]
  (when-not (m/validate schema value)
    (refusal :invalid-input :anomalies.job-store/invalid-input {:explain (me/humanize (m/explain schema value))})))

(defn ^{:stratum 2} unavailable
  "The store unavailable, keeping the ledger's anomaly `cause`."
  [cause]
  (refusal :unavailable :anomalies.job-store/store-unavailable {:job-store/ledger-anomaly cause}))
