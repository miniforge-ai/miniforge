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
(ns ai.miniforge.sandbox-lifecycle.runtime-containers
  "Join Kubernetes resource assignments to running containerd instances.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} roles {"workload" :workload "api" :api "db" :db})

(defn- ^{:stratum 0} quantity [unit text]
  ;; The provider emits whole millicores and MiB. Kubernetes can promote
  ;; exact multiples to cores or GiB. Refuse other representations.
  (when (string? text)
    (when-let [[_ n suffix] (re-matches #"([1-9][0-9]{0,8})(m|Gi|Mi)?" text)]
      (let [millicores {"m" 1 nil 1000}
            mebibytes {"Mi" 1 "Gi" 1024}]
        (when-let [scale (get (if (= unit :cpu) millicores mebibytes) suffix)]
          (* scale (parse-long n)))))))

(defn- ^{:stratum 0} running-id [status]
  (let [id (get status "containerID")
        state (get status "state")]
    (when (and (true? (get status "ready")) (map? state)
               (= #{"running"} (set (keys state))) (map? (get state "running")) (string? id))
      (second (re-matches #"containerd://([a-f0-9]{64})" id)))))

(defn- ^{:stratum 0} same-pod? [pod name state]
  (let [labels (get state "labels")]
    (and (= "CONTAINER_RUNNING" (get state "state"))
         (= name (get-in state ["metadata" "name"]))
         (= (get pod "name") (get labels "io.kubernetes.pod.name"))
         (= (get pod "namespace") (get labels "io.kubernetes.pod.namespace"))
         (= (get pod "uid") (get labels "io.kubernetes.pod.uid")))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} index-by [items path]
  (when (and (vector? items) (= (count roles) (count items)))
    (let [table (into {} (map (juxt #(get-in % path) identity)) items)]
      (when (= (count roles) (count table)) table))))

(defn- ^{:stratum 1} limits [row]
  (when (and (map? row) (= #{"cpu" "memory" "ephemeral-storage"} (set (keys row))))
    {:limits/cpu-millicores (quantity :cpu (get row "cpu"))
     :limits/memory-mib (quantity :bytes (get row "memory"))
     :limits/ephemeral-storage-mib (quantity :bytes (get row "ephemeral-storage"))}))

(defn- ^{:stratum 1} collect [pod runtime box status]
  (let [id (running-id status)
        entry (get runtime id)
        name (get box "name")]
    (when (and id (same-pod? pod name (get entry "status")))
      (let [resources (get-in entry ["info" "runtimeSpec" "linux" "resources"])]
        {:id id :name (roles name)
         :quota-us (get-in resources ["cpu" "quota"])
         :period-us (get-in resources ["cpu" "period"])
         :memory-bytes (get-in resources ["memory" "limit"])}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} inventory [pod spec state runtime]
  (let [assignments (index-by (get spec "containers") ["name"])
        statuses (index-by (get state "containerStatuses") ["name"])
        active (index-by runtime ["status" "id"])
        required (set (keys roles))]
    (when (and active (= required (set (keys assignments)) (set (keys statuses))))
      (mapv (fn [[name box]]
              (when-let [actual (collect pod active box (get statuses name))]
                (let [resources (get box "resources")]
                  (assoc actual :limits (limits (get resources "limits"))
                         :requests (limits (get resources "requests"))))))
            assignments))))
