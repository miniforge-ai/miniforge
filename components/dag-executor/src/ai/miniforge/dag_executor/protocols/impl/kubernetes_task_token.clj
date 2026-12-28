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
(ns ai.miniforge.dag-executor.protocols.impl.kubernetes-task-token
  "N11 egress §10.5: check native Job and Pod replies after admission mutations.")

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} listed?
  "True when `m`'s `k`, absent or a vector, holds only items that pass `ok?`."
  [ok? m k]
  (let [items (get m k [])]
    (and (vector? items) (every? ok? items))))

(def ^{:stratum 0} ^:private projected-sources
  "The projected volume sources a task pod may have: none can hold a
   credential. Kubernetes' others are a Secret, a service-account token and
   a pod certificate, which comes with its private key."
  #{"configMap" "downwardAPI" "clusterTrustBundle"})

(def ^{:stratum 0} ^:private volume-kinds
  "The volume types a task pod may have. Any other is refused, known or not:
   a CSI driver can fetch a secret, a host path can reach another pod's
   token, and a claim or a network file system holds whatever was put there."
  #{"emptyDir" "configMap" "downwardAPI" "projected"})

(defn- ^{:stratum 0} secret-free-env-var? [env-var]
  (and (map? env-var)
       (let [from (get env-var "valueFrom")]
         (or (nil? from) (and (map? from) (not (contains? from "secretKeyRef")))))))

(defn- ^{:stratum 0} secret-free-env-source? [env-source]
  (and (map? env-source) (not (contains? env-source "secretRef"))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} secret-free-volume? [volume]
  (and (map? volume)
       (every? volume-kinds (keys (dissoc volume "name")))
       (or (not (contains? volume "projected"))
           (let [sources (get-in volume ["projected" "sources"])]
             (and (vector? sources)
                  (every? #(and (map? %) (every? projected-sources (keys %))) sources))))))

(defn- ^{:stratum 1} secret-free-container? [container]
  (and (map? container)
       (listed? secret-free-env-var? container "env")
       (listed? secret-free-env-source? container "envFrom")))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} mount-disabled?
  "True when `pod-spec`, a Job template's or a Pod's spec as the API server
   returns it, sets `automountServiceAccountToken` to false and draws
   nothing from a Secret: only volumes of `volume-kinds`, with only
   `projected-sources` in a projected one, and no container, init
   container or ephemeral container whose `env` uses `secretKeyRef` or
   whose `envFrom` uses `secretRef`. Anything not in the shape the API
   server returns is refused."
  [pod-spec]
  (and (false? (get pod-spec "automountServiceAccountToken"))
       (listed? secret-free-volume? pod-spec "volumes")
       (every? (partial listed? secret-free-container? pod-spec)
               ["containers" "initContainers" "ephemeralContainers"])))

(comment (mount-disabled? {"automountServiceAccountToken" false}))
