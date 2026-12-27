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
(ns ai.miniforge.sandbox-admission.interface.approval
  "API surface class 1. Internal EDN check for independent control."
  (:require
   [ai.miniforge.sandbox-admission.independence :as review]
   [malli.core :as m])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} plain? [v]
  (and (map? v) (not (record? v)) (not (sorted? v))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} valid?
  (let [actor [:and [:fn plain?]
               [:map {:closed true}
                [:tenant :uuid] [:principal :uuid] [:session :uuid] [:controller :uuid]
                [:kind [:enum :agent-instance :human :service]]]]
        basis [:and [:fn plain?]
               [:map {:closed true}
                [:operation :uuid] [:task :uuid] [:attempt pos-int?]
                [:transaction [:and :string [:re #"\A[a-f0-9]{64}\z"]]]
                [:revision pos-int?] [:mapping-revision pos-int?]]]
        instant [:fn #(instance? Instant %)]]
    (m/validator
     [:tuple
      [:and [:fn plain?]
       [:map [:tenant :uuid] [:revision pos-int?] [:mapping-revision pos-int?]
        [:controllers [:and [:fn (complement record?)] [:map-of :uuid :uuid]]]]]
      basis actor actor
      [:and [:fn plain?]
       [:map {:closed true} [:basis basis] [:worker actor] [:reviewer actor]
        [:decision [:= :approve]] [:issued instant] [:expires instant]]]
      instant])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} independent?
  "Check a verified approval against the current tenant snapshot. Supply
   authenticated actors with canonical controller IDs and the recomputed
   transaction digest under the commit fence. True only rules out a conflict.
   The caller must still authorize the reviewer and the effect."
  [snapshot basis worker reviewer approval now]
  (and (valid? [snapshot basis worker reviewer approval now])
       (review/independent? snapshot basis worker reviewer approval now)))
