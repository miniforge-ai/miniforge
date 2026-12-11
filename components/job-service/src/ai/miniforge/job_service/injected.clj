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
(ns ai.miniforge.job-service.injected
  "The current time and new run ids, from the functions the service was
   given. One that throws, or answers a value of the wrong type, is a
   `port-failed` fault instead, as the identity ports treat their adapters."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service.refusal :as refusal]
   [slingshot.slingshot :refer [throw+ try+]])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} instant? [x] (instance? Instant x))

(defn ^{:stratum 0} answer
  [port f valid?]
  ;; `Object` also matches ex-info under try+; an Error is left to propagate.
  (let [value (try+
               (f)
               (catch Error _ (throw+))
               (catch Object _
                 (let [cause (ex-message (:throwable &throw-context))]
                   (refusal/refusal :fault :anomalies.job-service/port-failed {:port port :cause cause}))))]
    (if (or (anomaly/anomaly? value) (valid? value))
      value
      (refusal/refusal :fault :anomalies.job-service/port-failed {:port port}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} now [svc] (answer :now (:now svc) instant?))

(defn ^{:stratum 1} run-id [svc] (answer :run-id (:run-id svc) uuid?))

(comment
  (now {:now #(Instant/now)})
  (run-id {:run-id (constantly "run-1")}))
