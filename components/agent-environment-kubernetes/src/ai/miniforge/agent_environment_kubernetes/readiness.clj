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
(ns ai.miniforge.agent-environment-kubernetes.readiness
  "Whether an environment's pod is ready, from what `cluster/pod-state`
   read: the workload placed for its isolation level, and every declared
   service's container passing its readiness probe. A created pod or a
   Running phase alone is never ready."
  (:require
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.step :as step]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} container-ready?
  [pod container-name]
  (true? (get-in pod [:pod/containers container-name])))

(defn- ^{:stratum 0} placed?
  "True when the pod carries the isolation `label` and runs on `runtime`'s
   RuntimeClass; false when no runtime is mapped."
  [runtime label pod]
  (boolean (and runtime (= label (:pod/isolation pod)) (= (:runtime/class runtime) (:pod/runtime-class pod)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} service-step
  [pod {service-name :service/name}]
  (step/checked (keyword "service-ready" service-name) (container-ready? pod service-name)))

(defn ^{:stratum 1} ready?
  "True when the pod's Ready condition holds, it is placed for `label` on
   `runtime`, and the workload's and every declared service's container is
   ready: a pod without the workload container is never ready."
  [settings runtime label pod]
  (boolean (and (:pod/ready? pod)
                (placed? runtime label pod)
                (container-ready? pod manifests/container-name)
                (every? #(container-ready? pod (:service/name %)) (:kubernetes/services settings)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} steps
  "What an acquire's wait found: `:step/workload-ready`, a
   `:service-ready/<name>` step for each declared service, then
   `:step/pod-ready` for the pod's Ready condition, which a readiness gate
   can hold false with every container ready. Each is applied only when
   seen, so the receipt names what was not ready; a pod that could not be
   read fails them all."
  [settings runtime label pod]
  (let [workload? (and (placed? runtime label pod) (container-ready? pod manifests/container-name))]
    (-> [(step/checked :step/workload-ready workload?)]
        (into (map #(service-step pod %)) (:kubernetes/services settings))
        (conj (step/checked :step/pod-ready (:pod/ready? pod))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (steps {:kubernetes/services [{:service/name "db"}]} {:runtime/class nil} "shared-kernel"
         {:pod/isolation "shared-kernel" :pod/containers {"workload" true "db" false}})
  :rcf)
