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
(ns ai.miniforge.agent-environment-kubernetes.protected
  "What only the provider and the owner's administrators may change, or
   reach into, by the permission that each way takes."
  (:require
   [ai.miniforge.agent-environment-kubernetes.refusals :as refusals]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} workloads
  "A pod and each built-in kind that makes pods, as kubectl takes its resource."
  {"Pod" "pods" "Deployment" "deployments.apps" "ReplicaSet" "replicasets.apps" "DaemonSet" "daemonsets.apps"
   "StatefulSet" "statefulsets.apps" "ReplicationController" "replicationcontrollers" "Job" "jobs.batch" "CronJob" "cronjobs.batch"})

(def ^{:stratum 0} limits
  "Each kind that limits the pods of its namespace, likewise."
  {"NetworkPolicy" "networkpolicies.networking.k8s.io" "ResourceQuota" "resourcequotas" "LimitRange" "limitranges"})

(def ^{:private true :stratum 0} changing
  "Each verb that changes or removes an object that exists."
  ["patch" "update" "delete" "deletecollection"])

(defn ^{:stratum 0} questions
  "The questions of each verb of `table` on one resource, as `kubectl auth
   can-i` takes them, by that resource."
  [table]
  (into {} (for [[verbs resources] table, resource resources
                 :let [[kind subresource] (str/split resource #"/")]]
             [resource (for [verb verbs] (cond-> [verb kind] subresource (conj (str "--subresource=" subresource))))])))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} on-the-cluster
  "Verbs, and the resources of no namespace to refuse them on. Admission may
   rewrite any pod, and may guard no admission resource, so a permission
   decides those. A node's taint or status evicts its pods, and a new node
   may take pods it never runs. A RuntimeClass deleted and made again, or
   made where it is missing, may isolate nothing. An APIService may send a
   built-in kind's requests, network policies among them, to another server.
   A default PriorityClass sets the priority of each new pod that names none.
   A server apply makes a volume of a name with a patch of that name."
  [[(cons "create" changing) (into refusals/admission-resources ["nodes" "runtimeclasses.node.k8s.io" "apiservices.apiregistration.k8s.io"])]
   [["create" "patch" "update"] ["priorityclasses.scheduling.k8s.io"]]
   [["patch" "update"] ["nodes/status" "persistentvolumes"]]])

(def ^{:stratum 1} in-its-namespaces
  "Verbs, and the resources to refuse them on in the provider's namespaces.
   A pod's status takes new labels, by which network policies select it. A
   Job's ends it, once it counts enough successes, and a CronJob's starts
   one. A StatefulSet makes pods from a ControllerRevision's template.
   Admission reads a quota's limit from its status. An eviction deletes a
   pod, a binding places one, and an autoscaler scales a controller, with no
   other right."
  [[changing (concat (vals workloads) (vals limits))]
   [(cons "create" changing) ["controllerrevisions.apps"]]
   [["patch" "update"] (into ["deployments.apps/scale" "replicasets.apps/scale" "statefulsets.apps/scale" "replicationcontrollers/scale"
                              "pods/resize" "resourcequotas/status"]
                             (map #(str % "/status"))
                             (vals workloads))]
   [["create" "patch" "update"] ["horizontalpodautoscalers.autoscaling"]]
   [["create"] ["pods/eviction" "pods/binding" "bindings"]]
   [["get" "create"] ["pods/attach" "pods/portforward"]]
   [refusals/proxy-verbs ["pods/proxy" "services/proxy"]]])
