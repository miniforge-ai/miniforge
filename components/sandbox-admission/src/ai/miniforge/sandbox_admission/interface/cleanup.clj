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
(ns ai.miniforge.sandbox-admission.interface.cleanup
  "API surface class 1. Trusted standalone cleanup under independent authority."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.sandbox-admission.cleanup :as cleanup]
   [ai.miniforge.tenancy.interface :as tenancy]
   [malli.core :as m])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [x]
  (and (map? x) (not (sorted? x)) (not (record? x))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} valid?
  (let [instant [:fn #(instance? Instant %)]
        target [:and [:fn plain?]
                [:map {:closed true}
                 [:installation :uuid] [:operation :uuid] [:environment :uuid] [:owner :uuid]
                 [:lease [:and [:fn plain?] env/Lease]]]]
        permit [:and [:fn plain?]
                [:map {:closed true} [:decision :uuid] [:action [:= :cleanup]]
                 [:target target] [:issued instant] [:expires instant]]]
        ports [:and [:fn plain?]
               [:map {:closed true}
                [:controller [:and [:fn plain?] env/Controller]]
                [:expected [:and [:fn plain?] [:map [:ledger/kind [:= :file]]]]]
                [:acting [:and [:fn plain?] tenancy/ActingContext]]
                [:clock fn?] [:observe! fn?] [:record! fn?]]]]
    (m/validator [:tuple ports target permit])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} reconcile!
  "Supply a verified cleanup decision, the original owner's acting context and the
   pinned installation. Hold the current authority and target fence through return.
   Observe the exact target independently. Report :withdrawn only after both
   execution and preview have stopped and :absent only after complete inventory.
   Acknowledge the exact intent only after durable audit publication. Reconcile
   uncertainty before retry. The service still has to record the outcome."
  [ports target permit]
  (if (valid? [ports target permit])
    (cleanup/reconcile! ports target permit)
    {:cleanup :unknown}))

(comment (reconcile! nil nil nil))
