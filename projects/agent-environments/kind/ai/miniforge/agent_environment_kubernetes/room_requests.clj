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
(ns ai.miniforge.agent-environment-kubernetes.room-requests
  "The objects the room policy tests submit, and how they read the API
   server's replies."
  (:require
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} grace-bound
  "The most seconds the pod policies let a pod take to stop: the Kubernetes default."
  30)

(def ^{:stratum 0} day-seconds (* 24 60 60))

(def ^{:stratum 0} grace-refusal
  "A fragment of the room pod policy's refusal of a longer grace period."
  "at most 30 seconds to stop")

(defn ^{:stratum 0} probe-with-grace
  "A probe whose failure the kubelet answers by stopping the container within `seconds`."
  [seconds]
  {:exec {:command ["true"]} :terminationGracePeriodSeconds seconds})

(def ^{:stratum 0} room-labels
  "The namespace selector plus the restricted standard enforced on real rooms."
  {"pod-security.kubernetes.io/enforce" "restricted"
   "pod-security.kubernetes.io/enforce-version" "latest"
   "app.kubernetes.io/managed-by" "miniforge-agent-environment"
   "miniforge.ai/namespace-key" "true"})

(defn ^{:stratum 0} admitted? [reply] (= 0 (:kubectl/exit reply)))

(defn ^{:stratum 0} refused? [reply reason]
  (and (= 1 (:kubectl/exit reply)) (str/includes? (:kubectl/err reply) reason)))

(defn ^{:stratum 0} submit [run object]
  (run ["create" "-f" "-" "--dry-run=server"] (json/generate-string object)))

(defn ^{:stratum 0} web-service []
  {:apiVersion "v1" :kind "Service" :metadata {:name "web"}
   :spec {:selector {"app" "web"} :ports [{:port 80}]}})

(defn ^{:stratum 0} controller-pod [image]
  {:apiVersion "v1" :kind "Pod" :metadata {:name "app"}
   :spec {:automountServiceAccountToken false
          :securityContext {:runAsNonRoot true :runAsUser 65534 :seccompProfile {:type "RuntimeDefault"}}
          :containers [{:name "app" :image image
                        :securityContext {:allowPrivilegeEscalation false :capabilities {:drop ["ALL"]}}}]}})

(def ^{:stratum 0} reconciliation-bound
  "One minute for the controller to report its first pod or a rejection, inside the client deadline."
  "--timeout=60s")

(defn ^{:stratum 0} deployment [app spec]
  (let [labels {"app" app}]
    {:apiVersion "apps/v1" :kind "Deployment" :metadata {:name app}
     :spec {:selector {:matchLabels labels}
            :template {:metadata {:labels labels} :spec spec}}}))

(defn ^{:stratum 0} job [spec]
  {:apiVersion "batch/v1" :kind "Job" :metadata {:name "migration"}
   :spec {:template {:spec (assoc spec :restartPolicy "Never")}}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} space [room]
  {:apiVersion "v1" :kind "Namespace" :metadata {:name room :labels room-labels}})

(defn ^{:stratum 1} reconcile [key-run manifest resource condition]
  (is (admitted? (key-run ["create" "-f" "-"] (json/generate-string manifest))))
  (is (admitted? (key-run ["wait" resource (str "--for=condition=" condition) reconciliation-bound] nil))))

(defn ^{:stratum 1} security-refusal? [result]
  (or (refused? result "violates PodSecurity")
      (refused? result "miniforge-agent-environment-room-pods")))

(comment
  (refused? {:kubectl/exit 1 :kubectl/err "room pods may take at most 30 seconds to stop"} grace-refusal)
  :rcf)
