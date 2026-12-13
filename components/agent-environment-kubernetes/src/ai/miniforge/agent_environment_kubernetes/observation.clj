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
   state: Deployments, StatefulSets, DaemonSets and pods no controller owns,
   each with its pods; Services with their ready endpoints; Jobs with their
   pods; and the pod creations admission refused. A pod belongs to the
   controller its controller owner reference names. A pod the provider made
   to run a readiness check is no evidence and is left out. Pure: the
   provider makes the read and passes its parsed List."
  (:require
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.objects :as objects]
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

(def ^{:stratum 0} revision-unknown
  "The cause a DaemonSet gives without its template generation annotation, which the API server writes on every
   apps/v1 read: no pod can then be shown to be at its current template, so none counts and it is never ready."
  "daemonset/revision-unknown")

(defn- ^{:stratum 0} desired
  "How many pods a workload wants: a DaemonSet one on each node it should run on."
  [{:keys [kind spec status]}]
  (if (= "DaemonSet" kind) (get status :desiredNumberScheduled 0) (get spec :replicas 1)))

(defn- ^{:stratum 0} check-pod?
  "A pod labelled as one the provider made to run a readiness check, which admission lets only the provider label."
  [pod]
  (= "true" (objects/label pod (keyword manifests/check-label))))

(defn- ^{:stratum 0} ready-pod?
  "True when a pod's Ready condition is true and it is not being deleted."
  [pod]
  (and (objects/condition? pod "Ready") (not (objects/deleting? pod))))

(defn- ^{:stratum 0} pod-owners
  "The UIDs that control a workload's pods at its current revision. A Deployment's pods belong to its ReplicaSets, the
   current ones to the ReplicaSet at the Deployment's revision; any other workload controls its pods itself."
  [items {:keys [kind] :as workload}]
  (if (= "Deployment" kind)
    (let [sets (filter #(objects/controlled-by? #{(objects/uid-of workload)} %) (objects/of-kind "ReplicaSet" items))
          revision (objects/annotation workload objects/revision-annotation)
          current (filter #(objects/matches? revision (objects/annotation % objects/revision-annotation)) sets)]
      (set (map objects/uid-of current)))
    #{(objects/uid-of workload)}))

(defn- ^{:stratum 0} at-revision?
  "True when `pod` carries the revision a StatefulSet or DaemonSet now makes pods at. A Deployment's revision is its
   ReplicaSet's, which `pod-owners` picks, so its pods pass here."
  [{:keys [kind status] :as workload} pod]
  (case kind
    "StatefulSet" (objects/matches? (:updateRevision status) (objects/label pod objects/revision-hash-label))
    "DaemonSet" (objects/matches? (objects/annotation workload objects/template-generation-annotation)
                                  (objects/label pod objects/template-generation-label))
    true))

(defn- ^{:stratum 0} job-short?
  "True while an unfinished Job runs fewer pods than it wants now: its parallelism, or fewer when fewer completions
   remain. Without completions it wants its parallelism until a pod succeeds, then none: a work-queue Job only waits
   for its active pods once one has succeeded. Suspended, it wants none. Succeeded pods include those listed under
   `uncountedTerminatedPods`, which the controller counts before it moves them into `succeeded`."
  [{:keys [kind spec status] :as job}]
  (let [finished? (or (objects/condition? job "Complete") (objects/condition? job "Failed"))
        suspended? (true? (:suspend spec))
        parallelism (get spec :parallelism 1)
        succeeded (+ (get status :succeeded 0) (count (get-in status [:uncountedTerminatedPods :succeeded])))
        remaining (if-some [completions (:completions spec)]
                    (- completions succeeded)
                    (if (pos? succeeded) 0 parallelism))]
    (and (= "Job" kind) (not finished?) (not suspended?) (< (get status :active 0) (min parallelism remaining)))))

(defn- ^{:stratum 0} controller-short?
  "True while a ReplicaSet, StatefulSet or DaemonSet has made fewer pods than it wants. A ReplicaSet holds one
   revision's pods, and a StatefulSet deletes a pod before it makes its replacement, so their counts fall when a pod is
   refused. A DaemonSet's nodes still running an old pod count as scheduled, so it is short of nodes with a pod at
   its current template."
  [{:keys [kind spec status]}]
  (case kind
    ("ReplicaSet" "StatefulSet") (< (get status :replicas 0) (get spec :replicas 1))
    "DaemonSet" (< (get status :updatedNumberScheduled 0) (get status :desiredNumberScheduled 0))
    false))

(defn- ^{:stratum 0} pod-of
  "A pod's node architecture and the reasons in every container's current
   and last state, init containers included. Its images stay empty, the API
   giving no architectures for them. A container whose status message holds
   `exec format error`, the error for an image built for another
   architecture, is named instead; the message is workload output and is
   not kept. A container's last state is read for the error only while it
   waits or has failed: one running again, or an init container that has
   since succeeded, keeps the old message there."
  [architectures pod]
  (let [statuses (concat (get-in pod [:status :initContainerStatuses]) (get-in pod [:status :containerStatuses]))
        states (keep identity (mapcat (juxt :state :lastState) statuses))
        reasons #(into #{} (comp (keep (fn [state] (get-in state [% :reason]))) (remove str/blank?)) states)
        failing? #(or (get-in % [:state :waiting]) (not= 0 (get-in % [:state :terminated :exitCode] 0)))
        read-states #(if (failing? %) [:state :lastState] [:state])
        marked? (fn [status] (some #(str/includes? (str (:message %)) readiness/architecture-error-marker)
                                   (mapcat vals (keep status (read-states status)))))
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
  "A workload with the pods that decide whether it is ready: those at the current revision, a Deployment's through
   its current ReplicaSet, and not being deleted. An old or terminating pod's reasons and errors are no evidence
   now. Ready counts those pods whose Ready condition is true. Until the controller has seen the latest spec, none
   are ready and at least one is wanted, so a workload whose controller has done nothing yet is not satisfied. A
   DaemonSet without its template generation gives `revision-unknown` as its cause."
  [architectures items {:keys [kind metadata status] :as workload}]
  (let [owners (pod-owners items workload)
        current? #(and (objects/controlled-by? owners %) (at-revision? workload %) (not (objects/deleting? %)))
        pods (filter current? (objects/of-kind "Pod" items))
        seen? (<= (get metadata :generation 0) (get status :observedGeneration 0))
        wanted (if seen? (desired workload) (max 1 (desired workload)))
        ready (if seen? (count (filter #(objects/condition? % "Ready") pods)) 0)
        unknown? (and (= "DaemonSet" kind) (nil? (objects/annotation workload objects/template-generation-annotation)))]
    (cond-> {:workload/name (:name metadata)
             :workload/kind (str/lower-case kind)
             :workload/desired wanted
             :workload/ready ready
             :workload/pods (mapv #(pod-of architectures %) pods)}
      unknown? (assoc :workload/causes #{revision-unknown}))))

(defn- ^{:stratum 1} pod-workload
  "A pod no controller owns, the provider's own among them, as a workload of one pod: ready once its Ready condition
   is true and it is not being deleted, or once it has succeeded. A pod being deleted carries no evidence."
  [architectures pod]
  (let [ready? (or (ready-pod? pod) (= "Succeeded" (get-in pod [:status :phase])))
        pods (if (objects/deleting? pod) [] [(pod-of architectures pod)])]
    {:workload/name (get-in pod [:metadata :name])
     :workload/kind (str/lower-case (:kind pod))
     :workload/desired 1
     :workload/ready (if ready? 1 0)
     :workload/pods pods}))

(defn- ^{:stratum 1} job-of
  "A Job, how it ended from its conditions, and the pods it controls, whose evidence the classifier reads as a
   workload's pods'. A Job that succeeded has none: a failed attempt before its success is no evidence now."
  [architectures items job]
  (let [status (cond (objects/condition? job "Complete") :job/succeeded
                     (objects/condition? job "Failed") :job/failed
                     :else :job/running)
        controlled (filter #(objects/controlled-by? #{(objects/uid-of job)} %) (objects/of-kind "Pod" items))
        pods (if (= :job/succeeded status) [] controlled)]
    {:job/name (get-in job [:metadata :name])
     :job/status status
     :job/pods (mapv #(pod-of architectures %) pods)}))

(defn- ^{:stratum 1} refusals
  "What admission said each time it refused a pod a controller made, for each controller still in the read and still
   short of pods: an event about a controller since fixed or deleted is no refusal now."
  [items]
  (let [short (into #{} (comp (filter #(or (job-short? %) (controller-short? %))) (map objects/uid-of)) items)]
    (into [] (comp (filter #(and (= "FailedCreate" (:reason %)) (contains? short (get-in % [:involvedObject :uid]))))
                   (map :message) (remove str/blank?) (distinct))
          (objects/of-kind "Event" items))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observed-state
  "The observed state of `namespace` from `listed`, the parsed List of `listed-kinds` there, with `architectures`
   from `node-architectures`. A Service of type ExternalName or with no ports routes to no endpoint and is left out.
   A pod a controller owns counts only under its workload, and a check pod not at all."
  [environment-uid namespace cluster-domain architectures listed]
  (let [items (:items listed)
        routed? #(and (seq (get-in % [:spec :ports])) (not= "ExternalName" (get-in % [:spec :type])))
        controlled (mapv #(workload-of architectures items %) (filter #(workload-kinds (:kind %)) items))
        standalone (mapv #(pod-workload architectures %)
                         (remove #(or (objects/controlled? %) (check-pod? %)) (objects/of-kind "Pod" items)))
        slices (objects/of-kind "EndpointSlice" items)
        services (mapv #(service-of slices %) (filter routed? (objects/of-kind "Service" items)))]
    {:observed/environment-uid environment-uid
     :observed/namespace namespace
     :observed/cluster-domain cluster-domain
     :observed/refusals (refusals items)
     :observed/workloads (into controlled standalone)
     :observed/services services
     :observed/jobs (mapv #(job-of architectures items %) (objects/of-kind "Job" items))}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (node-architectures "node-a\tarm64\nnode-b\t\n")
  :rcf)
