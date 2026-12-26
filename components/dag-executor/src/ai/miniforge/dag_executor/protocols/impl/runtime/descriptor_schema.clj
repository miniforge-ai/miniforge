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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.descriptor-schema
  "The runtime descriptor's boundary schema (N11-delta §2) and its
   validation. `descriptor/make-descriptor` validates every descriptor it
   builds here; consumers inside the component trust the shape."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

;; Boundary schema
(def ^{:stratum 0} DescriptorSchema
  "Schema for a runtime descriptor — the parameterization of the OCI-CLI
   executor. Validated at the descriptor-construction boundary; consumers
   inside the component trust the shape."
  [:map
   [:runtime/kind         :keyword]
   [:runtime/executable   :string]
   [:runtime/version      [:maybe :string]]
   [:runtime/rootless?    :boolean]
   [:runtime/capabilities [:set :keyword]]])

;------------------------------------------------------------------------------ Layer 1

;; Validation
(defn ^{:stratum 1} validate-descriptor-result
  "Validate a constructed descriptor. Returns descriptor on success or a
   canonical invalid-input anomaly on schema drift."
  [descriptor]
  (if (m/validate DescriptorSchema descriptor)
    descriptor
    (anomaly/validation-anomaly
     (messages/t :descriptor/invalid-schema)
     :runtime/descriptor
     descriptor
     (m/explain DescriptorSchema descriptor))))

;------------------------------------------------------------------------------ Layer 2

;; Boundary
(defn ^{:stratum 2} validate-descriptor!
  "Boundary wrapper around the canonical anomaly-returning
   `validate-descriptor-result`. This preserves fail-fast descriptor
   construction for callers while keeping schema drift representable as data."
  [descriptor]
  (let [result (validate-descriptor-result descriptor)]
    (if (anomaly/anomaly? result)
      (throw (ex-info (:anomaly/message result)
                      {:runtime/invalid-descriptor descriptor}))
      result)))
