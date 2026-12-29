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
(ns ai.miniforge.sandbox-lifecycle.interface.acquisition
  "API surface class 1. Publish a confirmed standalone provider outcome."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.sandbox-lifecycle.settlement :as settlement]
   [ai.miniforge.sandbox-lifecycle.start :as start])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} translate
  (messages/create-translator "config/sandbox-lifecycle/messages/system.edn" :sandbox-lifecycle/messages))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} record!
  "Hold the transition fence and supply the confirmed first acquisition
   or definite pre-allocation failure from the protected effect store.
   Reconcile uncertain outcomes first. This receipt cannot authorize use."
  [ports facts attempt outcome now]
  (if (and (uuid? attempt) (instance? Instant now) (start/valid? facts)
           (settlement/valid? outcome) (= (:operation facts) (:operation-id outcome)))
    (settlement/record! ports facts attempt outcome now)
    (anomaly/anomaly :invalid-input (translate :invalid) {})))
