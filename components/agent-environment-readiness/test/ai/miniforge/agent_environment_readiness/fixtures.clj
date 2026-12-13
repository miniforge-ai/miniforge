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
(ns ai.miniforge.agent-environment-readiness.fixtures
  "fixture-shop: a frontend, an API, a queue worker and a database, a
   migration Job, and one check of each kind. Every value here is ready."
  (:require
   [ai.miniforge.agent-environment-readiness.interface :as readiness]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} sha (apply str (repeat 64 "1")))

(def ^{:stratum 0} browser-image
  (str "registry.example.com/mirror/playwright:1.49@sha256:" (apply str (repeat 64 "3"))))

(def ^{:stratum 0} namespace-name "mf-env-0123456789abcdef01234567")

(def ^{:stratum 0} environment-uid "cluster-uid-1/ns-uid-1")

(defn ^{:stratum 0} http-check
  [check-name service port path]
  {:check/name check-name :check/kind :check/http :check/timeout-seconds 10 :check/service service
   :check/port port :check/path path :check/expect-status 200})

(defn ^{:stratum 0} service
  [service-name port]
  {:service/name service-name :service/ports #{port} :service/ready-endpoints #{(str service-name "-0")}})

(defn ^{:stratum 0} workload
  "One ready replica on an amd64 node, its image built for amd64 and arm64."
  [kind workload-name]
  {:workload/name workload-name :workload/kind kind :workload/desired 1 :workload/ready 1
   :workload/pods [{:pod/name (str workload-name "-0") :pod/node-architecture "amd64"
                    :pod/images [{:image/digest (str "sha256:" (apply str (repeat 64 "2")))
                                  :image/architectures #{"amd64" "arm64"}}]
                    :pod/waiting-reasons #{} :pod/terminated-reasons #{}}]})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} declaration
  {:declaration/contract readiness/contract-version
   :declaration/timeout-seconds 900
   :declaration/checks
   [(http-check :frontend "frontend" 8080 "/")
    (http-check :api-health "api" 3000 "/health")
    {:check/name :db-port :check/kind :check/tcp :check/timeout-seconds 5 :check/service "db" :check/port 5432}
    {:check/name :orders-rule :check/kind :check/command :check/timeout-seconds 60
     :check/argv ["bin/check-orders" "--tenant" "tenant-a"] :check/expect-exit-code 0}
    {:check/name :browser :check/kind :check/image :check/timeout-seconds 300 :check/image browser-image
     :check/argv ["npx" "playwright" "test"] :check/expect-exit-code 0}]})

(def ^{:stratum 1} observed
  {:observed/environment-uid environment-uid
   :observed/namespace namespace-name
   :observed/cluster-domain "cluster.local"
   :observed/refusals []
   :observed/workloads [(workload "deployment" "frontend") (workload "deployment" "api")
                        (workload "deployment" "queue-worker") (workload "statefulset" "db")]
   :observed/services [(service "frontend" 8080) (service "api" 3000) (service "db" 5432)]
   :observed/jobs [{:job/name "migrate" :job/status :job/succeeded}]})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} evidence
  {:evidence/observed observed
   :evidence/results [{:result/check :frontend :result/status 200} {:result/check :api-health :result/status 200}
                      {:result/check :db-port :result/connected? true} {:result/check :orders-rule :result/exit-code 0}
                      {:result/check :browser :result/exit-code 0}]
   :evidence/command-exit-code nil})
