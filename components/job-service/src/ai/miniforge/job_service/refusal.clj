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
(ns ai.miniforge.job-service.refusal
  "Anomalies the job service returns. The subtype names the reason and keys
   the message. A refusal a caller can act on carries `:job-service/error`,
   the job-contract error code its response sends."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  (messages/create-translator "config/job-service/messages/system.edn" :job-service/messages))

(defn ^{:stratum 0} caught?
  "The `try+` selector for a throw the service answers as a fault: anything
   but an Error. `try+` hands it ex-info's data, the object `throw+` threw,
   or the Throwable itself. An Error is left to propagate."
  [thrown]
  (not (instance? Error thrown)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} refusal
  [type subtype data]
  (anomaly/sub-anomaly type subtype (t subtype) data))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} error
  [type subtype code data]
  (refusal type subtype (assoc data :job-service/error code)))

(comment
  (map caught? [{} (RuntimeException.) (StackOverflowError.)])
  (refusal :invalid-input :anomalies.job-service/invalid-ports {})
  (error :conflict :anomalies.job-service/key-conflict :key-conflict {}))
