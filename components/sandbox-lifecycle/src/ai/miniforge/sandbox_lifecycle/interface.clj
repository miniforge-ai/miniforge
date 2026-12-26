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
(ns ai.miniforge.sandbox-lifecycle.interface
  "The opt-in Sandbox resource stream is independent of workflow events."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.sandbox-lifecycle.mutation :as mutation]
   [ai.miniforge.sandbox-lifecycle.observation :as observation]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} translate
  (messages/create-translator "config/sandbox-lifecycle/messages/system.edn" :sandbox-lifecycle/messages))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} decode-mutation
  "Decode the exact raw POST path, vector of Idempotency-Key field values,
   byte limit and UTF-8 JSON bytes. Check method, media type, authentication,
   supported capabilities, catalog, permissions and lease outside this reader."
  [path headers limit data]
  (or (mutation/decode path headers limit data)
      (anomaly/anomaly :invalid-input (translate :invalid-mutation) {})))

(defn ^{:stratum 1} decode-event
  "Decode one UTF-8 observation under the selected Sandbox-Event-Version.
   Supply the deployment byte limit. A valid envelope alone proves neither
   authorization nor a match to the current operation, target or lease."
  [version limit data]
  (if (= "1.0" version)
    (or (when (and (pos-int? limit) (bytes? data) (<= (alength ^bytes data) limit))
          (observation/decode data))
        (anomaly/anomaly :invalid-input (translate :invalid) {}))
    (anomaly/anomaly :unsupported (translate :unsupported) {})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} decode-bound-event
  "Match an observation to the trusted lifecycle context. Supply tenant and
   operation as UUID strings in :tenant and :operation. Provide :producer,
   :source, :target and :generation. Use nil for absent source, target or
   lease generation. Authorize separately."
  [version limit expected data]
  (anomaly/let-ok [event (decode-event version limit data)]
    (if (observation/matches? expected event)
      event
      (anomaly/anomaly :invalid-input (translate :invalid) {}))))

(comment
  (decode-event "1.0" 1024 (byte-array 0)))
