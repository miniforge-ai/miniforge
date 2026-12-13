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
(ns ai.miniforge.agent-environment-readiness.observed
  "What an environment's workloads look like, as any provider can report it:
   workloads with ready and desired counts, their pods' waiting and
   terminated reasons, image and node architectures, Services with their
   ready endpoints, Jobs and optionally their pods, and what admission
   refused."
  (:require
   [ai.miniforge.agent-environment-readiness.schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} architecture-error-marker
  "The text Linux gives, through runc or crun, when it cannot execute a binary
   built for another architecture. A status message or log holding it is the
   only evidence kept of the error; the text around it is never kept."
  "exec format error")

(def ^{:stratum 0} Pod
  "A pod: its node's architecture (nil until scheduled), the architectures
   each of its images was built for, and its containers' reasons. A provider
   that cannot learn an image's architectures may report instead, as
   `:pod/architecture-errors`, each container whose status message or log
   tail held `exec format error`, the error for an image built for another
   architecture. It names the container and where the error was found, never
   the text: that is workload output and may hold secrets."
  [:map {:closed true}
   [:pod/name schema/DnsSubdomain]
   [:pod/node-architecture [:maybe schema/Architecture]]
   [:pod/images [:vector [:map {:closed true}
                          [:image/digest schema/ImageDigest]
                          [:image/architectures [:set {:min 1} schema/Architecture]]]]]
   [:pod/waiting-reasons [:set schema/NonBlank]]
   [:pod/terminated-reasons [:set schema/NonBlank]]
   [:pod/architecture-errors {:optional true} [:set [:map {:closed true}
                                                      [:error/container schema/NamespaceName]
                                                      [:error/source [:enum :source/message :source/log-tail]]]]]])

(def ^{:stratum 0} Service
  "A Service, its ports, and the ready endpoints its selector picked."
  [:map {:closed true}
   [:service/name schema/DnsLabel]
   [:service/ports [:set {:min 1} schema/Port]]
   [:service/ready-endpoints [:set schema/NonBlank]]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Job
  "A Job, whether it succeeded, failed or still runs, read from the Job alone; and optionally its pods, whose
   architecture evidence counts as a workload's pods' does. A provider gives a Job that succeeded no pods."
  [:map {:closed true}
   [:job/name schema/DnsSubdomain]
   [:job/status [:enum :job/running :job/succeeded :job/failed]]
   [:job/pods {:optional true} [:vector Pod]]])

(def ^{:stratum 1} Workload
  "A workload of a kind such as `deployment` or `statefulset`; a namespace may hold two kinds with one name. Its pods
   are those that decide whether it is ready now: at its current revision and not being deleted. Its causes are what
   the provider saw on the workload itself that keeps its pods from counting, such as a revision it cannot read."
  [:map {:closed true}
   [:workload/name schema/DnsSubdomain]
   [:workload/kind schema/DnsLabel]
   [:workload/desired nat-int?]
   [:workload/ready nat-int?]
   [:workload/pods [:vector Pod]]
   [:workload/causes {:optional true} [:set schema/NonBlank]]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} ObservedState
  "One read of an environment. A refusal is admission's message for an object it refused; the cluster
   domain is the one the cluster's DNS serves, `cluster.local` unless the cluster sets another."
  [:map {:closed true}
   [:observed/environment-uid schema/NonBlank]
   [:observed/namespace schema/NamespaceName]
   [:observed/cluster-domain schema/ClusterDomain]
   [:observed/refusals [:vector schema/NonBlank]]
   [:observed/workloads [:vector Workload]]
   [:observed/services [:vector Service]]
   [:observed/jobs [:vector Job]]])

;------------------------------------------------------------------------------ Rich Comment
(comment
  (require '[malli.core :as m])
  (m/explain Service {:service/name "api" :service/ports #{3000} :service/ready-endpoints #{}})
  :rcf)
