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
   tied to their controllers, read by condition, label and annotation. Pure.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} revision-annotation
  "The revision a Deployment controller writes on the Deployment and on each of its ReplicaSets; the ReplicaSet
   whose revision matches the Deployment's makes its current pods."
  :deployment.kubernetes.io/revision)

(def ^{:stratum 0} template-generation-annotation
  "The DaemonSet's pod template generation, raised only when the template changes. `metadata.generation` also rises
   for other spec changes, so it cannot be compared with a pod's label."
  :deprecated.daemonset.template.generation)

(def ^{:stratum 0} template-generation-label
  "The template generation a DaemonSet controller labels each of its pods with."
  :pod-template-generation)

(def ^{:stratum 0} revision-hash-label
  "The ControllerRevision a StatefulSet controller labels each of its pods with; `status.updateRevision` names the
   current one."
  :controller-revision-hash)

(defn ^{:stratum 0} of-kind [kind items] (filter #(= kind (:kind %)) items))

(defn ^{:stratum 0} uid-of [object] (get-in object [:metadata :uid]))

(defn ^{:stratum 0} label [object k] (get-in object [:metadata :labels k]))

(defn ^{:stratum 0} annotation [object k] (get-in object [:metadata :annotations k]))

(defn ^{:stratum 0} matches?
  "True when `expected` is known and `actual` equals it, so an unknown revision matches no object."
  [expected actual]
  (and (some? expected) (= expected actual)))

(defn ^{:stratum 0} controlled-by?
  "True when one of `owners`, a set of UIDs, is `object`'s controller: its owner reference is marked as the
   controller. Another owner reference only ties the object's deletion to that owner."
  [owners object]
  (boolean (some #(and (:controller %) (contains? owners (:uid %))) (get-in object [:metadata :ownerReferences]))))

(defn ^{:stratum 0} controlled?
  "True when an owner reference marks its owner as `object`'s controller, unless that owner is a Namespace. The
   provider's own pods name their Namespace as controller only so that no other controller adopts them; such a pod
   still stands alone."
  [object]
  (boolean (some #(and (:controller %) (not= "Namespace" (:kind %))) (get-in object [:metadata :ownerReferences]))))

(defn ^{:stratum 0} deleting?
  "True once `object` is being deleted: a pod stays Ready through its grace period."
  [object]
  (some? (get-in object [:metadata :deletionTimestamp])))

(defn ^{:stratum 0} condition?
  "True when `object` has a condition of `type` with status True."
  [object type]
  (boolean (some #(and (= type (:type %)) (= "True" (:status %))) (get-in object [:status :conditions]))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (of-kind "Pod" [{:kind "Pod"} {:kind "Service"}])
  (matches? nil nil)
  (controlled? {:metadata {:ownerReferences [{:kind "ReplicaSet" :uid "r1" :controller true}]}})
  :rcf)
