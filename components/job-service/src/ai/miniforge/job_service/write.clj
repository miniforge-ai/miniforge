;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.job-service.write
  "Keep admission and execution claims closed while store writes or ownership are uncertain."
  (:require
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.refusal :as refusal]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ready?
  "Only explicit confirmation from both trusted probes permits writes."
  [{:keys [store-write-ready? ownership-ready?]}]
  (and (true? (injected/called :store-write-ready store-write-ready?))
       (true? (injected/called :ownership-ready ownership-ready?))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} require-ready
  "Return a sanitized refusal while either probe cannot confirm readiness."
  [svc]
  (when-not (ready? svc)
    (refusal/error :unavailable :anomalies.job-service/not-write-ready :not-write-ready {})))

(comment
  (ready? {:store-write-ready? (constantly true) :ownership-ready? (constantly false)}))
