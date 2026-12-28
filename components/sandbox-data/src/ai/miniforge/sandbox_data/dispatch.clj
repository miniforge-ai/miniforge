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
(ns ai.miniforge.sandbox-data.dispatch
  "Derive the initial workspace request from the rechecked orders placement."
  (:require [ai.miniforge.agent-environment.interface :as environment])
  (:import (java.time Duration Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} deadline [^Instant start ^Instant end seconds]
  (let [lifetime (Duration/ofSeconds seconds)]
    (if (pos? (.compareTo (Duration/between start end) lifetime))
      (.plus start lifetime)
      end)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} placement
  [{:keys [principal admission target policy admitted-at expires-at policy-revision policy-hash]}
   {:keys [workspace plan digest]} ^Instant now]
  (let [end (deadline admitted-at expires-at (:lifetime-seconds plan))]
    (when (and (= policy-revision (:policy-revision plan))
               (not (.isBefore now admitted-at)) (.isBefore now end))
      {:policy policy :target target :expires-at end
       :environment (merge (:scope admission)
                           {:environment/contract-version environment/contract-version
                            :environment/template-hash digest :environment/principal-id principal
                            :environment/policy-hash policy-hash :environment/isolation (:isolation plan)
                            :environment/expires-at end :environment/limits workspace})})))
