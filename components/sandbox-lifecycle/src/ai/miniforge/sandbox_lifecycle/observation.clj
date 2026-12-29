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
(ns ai.miniforge.sandbox-lifecycle.observation
  "Closed Sandbox event envelope. The lifecycle writer checks the operation
   bindings and permissions separately, before allocating a stream position."
  (:require
   [ai.miniforge.sandbox-lifecycle.document :as document]
   [ai.miniforge.sandbox-lifecycle.registry :as registry]
   [ai.miniforge.sandbox-lifecycle.timestamp :as timestamp]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} valid? [event]
  (let [payload (get event "payload")
        validate (get registry/validators (get event "type"))
        target (get event "environmentId")]
    (boolean
     (and validate (registry/envelope? event) (validate payload)
          (or target (not (contains? event "leaseGeneration")))
          (or (nil? target) (not= target (get event "sourceEnvironmentId")))
          (or (not= "sandbox.usage" (get event "type"))
              (neg? (compare (timestamp/utc (get payload "start")) (timestamp/utc (get payload "end")))))))))

(defn ^{:stratum 0} matches? [expected event]
  (and (map? expected) (not (record? expected)) (= 6 (count expected))
       (= {:tenant (event "tenantId") :operation (event "operationId") :producer (event "producer")
           :source (event "sourceEnvironmentId") :target (event "environmentId")
           :generation (event "leaseGeneration")}
          (into {} expected))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} decode [bytes]
  (when (bytes? bytes)
    (try+
      (let [event (document/read-object bytes)]
        (when (valid? event) event))
      (catch Exception _ nil))))
