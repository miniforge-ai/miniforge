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
(ns ai.miniforge.agent-environment-kubernetes.observation
  "One read of an environment's namespace as the provider-neutral observed
   state: Deployments, StatefulSets and DaemonSets with their pods, Services
   with their ready endpoints, Jobs, and the pod creations admission
   refused. Pure: the provider makes the read and passes its parsed List."
  (:require
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} listed-kinds
  "Everything the read lists in the namespace, in one kubectl call."
  (str "deployments.apps,statefulsets.apps,daemonsets.apps,replicasets.apps,jobs.batch,"
       "pods,services,endpointslices.discovery.k8s.io,events"))

(def ^{:stratum 0} node-query
  "Each node's name and architecture label, one node per line."
  ["get" "nodes" "-o" "jsonpath={range .items[*]}{.metadata.name}{\"\\t\"}{.metadata.labels.kubernetes\\.io/arch}{\"\\n\"}{end}"])

(def ^{:stratum 0} workload-kinds #{"Deployment" "StatefulSet" "DaemonSet"})

(def ^{:stratum 0} pod-makers
  "The controllers that create pods, whose refused creations admission reports as events."
  #{"ReplicaSet" "StatefulSet" "DaemonSet" "Job"})

(defn- ^{:stratum 0} of-kind [kind items] (filter #(= kind (:kind %)) items))

(defn- ^{:stratum 0} uid-of [object] (get-in object [:metadata :uid]))

(defn- ^{:stratum 0} owned-by? [owners object] (boolean (some #(contains? owners (:uid %)) (get-in object [:metadata :ownerReferences]))))

(defn- ^{:stratum 0} condition? [object type]
  (boolean (some #(and (= type (:type %)) (= "True" (:status %))) (get-in object [:status :conditions]))))

(defn- ^{:stratum 0} counts
  "A workload's desired pods, ready pods, pods at the current revision and pods in all."
  [{:keys [kind spec status]}]
  (if (= "DaemonSet" kind)
    [(get status :desiredNumberScheduled 0) (get status :numberReady 0) (get status :updatedNumberScheduled 0)
     (get status :currentNumberScheduled 0)]
    [(get spec :replicas 1) (get status :readyReplicas 0) (get status :updatedReplicas 0) (get status :replicas 0)]))

(defn- ^{:stratum 0} short-of-pods?
  "True while a pod-making controller has made fewer pods than it wants, or a Job has not finished."
  [{:keys [kind spec status]}]
  (case kind
    "Job" (not-any? #(and (#{"Complete" "Failed"} (:type %)) (= "True" (:status %))) (:conditions status))
    "DaemonSet" (< (get status :currentNumberScheduled 0) (get status :desiredNumberScheduled 0))
    (< (get status :replicas 0) (get spec :replicas 1))))

(defn- ^{:stratum 0} pod-of
  "A pod's node architecture and the reasons in every container's current
   and last state, init containers included. Its images stay empty, the API
   giving no architectures for them. A container whose status message holds
   `exec format error`, the error for an image built for another
   architecture, is named instead; the message is workload output and is
   not kept."
  [architectures pod]
  (let [statuses (concat (get-in pod [:status :initContainerStatuses]) (get-in pod [:status :containerStatuses]))
        states (keep identity (mapcat (juxt :state :lastState) statuses))
        reasons #(into #{} (comp (keep (fn [state] (get-in state [% :reason]))) (remove str/blank?)) states)
        marked? (fn [status] (some #(str/includes? (str (:message %)) readiness/architecture-error-marker)
                                   (mapcat vals (keep status [:state :lastState]))))
        errors (into #{} (comp (filter marked?) (map #(hash-map :error/container (:name %) :error/source :source/message)))
                     statuses)]
    (cond-> {:pod/name (get-in pod [:metadata :name])
             :pod/node-architecture (get architectures (get-in pod [:spec :nodeName]))
             :pod/images []
             :pod/waiting-reasons (reasons :waiting)
             :pod/terminated-reasons (reasons :terminated)}
      (seq errors) (assoc :pod/architecture-errors errors))))

(defn- ^{:stratum 0} service-of
  "A Service's ports and the addresses of its ready endpoints, an endpoint with no ready condition counted ready."
  [slices {{service-name :name} :metadata spec :spec}]
  {:service/name service-name
   :service/ports (into #{} (map :port) (:ports spec))
   :service/ready-endpoints (into #{} (comp (filter #(= service-name (get-in % [:metadata :labels :kubernetes.io/service-name])))
                                            (mapcat :endpoints)
                                            (remove #(false? (get-in % [:conditions :ready])))
                                            (mapcat :addresses))
                                  slices)})

(defn ^{:stratum 0} node-architectures
  "Each node's architecture by name from `node-query`'s output, nil for a node without the label."
  [out]
  (into {} (map #(let [[node arch] (str/split % #"\t")] [node arch])) (str/split-lines (str out))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} workload-of
  "A workload with its pods, a Deployment's through its ReplicaSets. Ready counts only pods at the current revision:
   the ready pods less the pods of older revisions, which may be the ready ones. None count until the controller
   has seen the latest spec."
  [architectures items {:keys [kind metadata status] :as workload}]
  (let [owners (if (= "Deployment" kind)
                 (into #{} (comp (filter #(owned-by? #{(:uid metadata)} %)) (map uid-of)) (of-kind "ReplicaSet" items))
                 #{(:uid metadata)})
        [desired ready updated total] (counts workload)
        current? (<= (get metadata :generation 0) (get status :observedGeneration 0))
        ready-current (if current? (min updated (max 0 (- ready (max 0 (- total updated))))) 0)
        pods (into [] (comp (filter #(owned-by? owners %)) (map #(pod-of architectures %))) (of-kind "Pod" items))]
    {:workload/name (:name metadata)
     :workload/kind (str/lower-case kind)
     :workload/desired desired
     :workload/ready ready-current
     :workload/pods pods}))

(defn- ^{:stratum 1} job-of [job]
  {:job/name (get-in job [:metadata :name])
   :job/status (cond (condition? job "Complete") :job/succeeded (condition? job "Failed") :job/failed :else :job/running)})

(defn- ^{:stratum 1} refusals
  "What admission said each time it refused a pod a controller made, for each controller still in the read and still
   short of pods: an event about a controller since fixed or deleted is no refusal now."
  [items]
  (let [short (into #{} (comp (filter #(and (pod-makers (:kind %)) (short-of-pods? %))) (map uid-of)) items)]
    (into [] (comp (filter #(and (= "FailedCreate" (:reason %)) (contains? short (get-in % [:involvedObject :uid]))))
                   (map :message) (remove str/blank?) (distinct))
          (of-kind "Event" items))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observed-state
  "The observed state of `namespace` from `listed`, the parsed List of `listed-kinds` there, with `architectures`
   from `node-architectures`. A Service of type ExternalName or with no ports routes to no endpoint and is left out."
  [environment-uid namespace cluster-domain architectures listed]
  (let [items (:items listed)
        routed? #(and (seq (get-in % [:spec :ports])) (not= "ExternalName" (get-in % [:spec :type])))
        workloads (mapv #(workload-of architectures items %) (filter #(workload-kinds (:kind %)) items))
        services (mapv #(service-of (of-kind "EndpointSlice" items) %) (filter routed? (of-kind "Service" items)))]
    {:observed/environment-uid environment-uid
     :observed/namespace namespace
     :observed/cluster-domain cluster-domain
     :observed/refusals (refusals items)
     :observed/workloads workloads
     :observed/services services
     :observed/jobs (mapv job-of (of-kind "Job" items))}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (node-architectures "node-a\tarm64\nnode-b\t\n")
  :rcf)
