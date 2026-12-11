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
(ns ai.miniforge.agent-environment-kubernetes.objects
  "Kubernetes objects as a kubectl JSON list gives them: picked by kind,
   tied to their owners, read by condition. Pure.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} of-kind [kind items] (filter #(= kind (:kind %)) items))

(defn ^{:stratum 0} uid-of [object] (get-in object [:metadata :uid]))

(defn ^{:stratum 0} owned-by?
  "True when one of `owners`, a set of UIDs, owns `object`."
  [owners object]
  (boolean (some #(contains? owners (:uid %)) (get-in object [:metadata :ownerReferences]))))

(defn ^{:stratum 0} condition?
  "True when `object` has a condition of `type` with status True."
  [object type]
  (boolean (some #(and (= type (:type %)) (= "True" (:status %))) (get-in object [:status :conditions]))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (of-kind "Pod" [{:kind "Pod"} {:kind "Service"}])
  :rcf)
