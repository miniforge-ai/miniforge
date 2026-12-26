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
(ns ai.miniforge.sandbox-admin.samples
  "Synthetic v1 response bodies.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now "2026-01-15T12:00:00Z")

(def ^{:stratum 0} digest (apply str (repeat 64 "a")))

(def ^{:private true :stratum 0} apollo {:id "p-apollo" :name "Apollo"})

(def ^{:stratum 0} hidden-project {:id "p-hidden" :name "Hidden project"})

(def ^{:stratum 0} operation
  {:operationId "00000000-0000-4000-8000-000000000001" :operationRevision 1 :cancellable false :action "reset" :state "admitted" :environmentId "env-1"
   :requestedAt "2026-01-15T11:59:00Z" :changedAt "2026-01-15T11:59:10Z"})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} definition
  {:id "billing-app" :version "1.4.0" :project apollo :isolation "dedicated-kernel" :lifetimeSeconds 14400
   :data {:kind "synthetic" :profile "small" :seed 42}})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} plan
  {:planRef "plan-1" :planDigest digest :project apollo :definition "billing-app" :definitionVersion "1.4.0" :sourceRevision "4f2a9c1" :access "private"
   :services [{:name "db" :artifact (str "sha256:" digest)} {:name "web" :artifact (str "sha256:" digest)}]
   :data (assoc (:data definition) :schemaVersion "3" :generatorVersion "2.1" :clock "2026-01-01T00:00:00Z") :isolation {:requested "dedicated-kernel" :available true}
   :limits {:cpuMillicores 2000 :memoryMib 4096 :storageMib 10240} :lifetimeSeconds 14400
   :egress "none" :preview true :cost {:status "unknown"}})

(def ^{:stratum 2} environment
  {:environmentId "env-1" :name "checkout-fix" :project apollo :definition "billing-app 1.4.0" :owner {:name "Ada"}
   :state "ready" :access "active" :cleanup "none" :expiresAt "2026-01-15T14:00:00Z" :observedAt "2026-01-15T11:59:30Z"
   :revision 7 :leaseId "lease-1" :leaseGeneration 3 :cloneDestinations [apollo {:id "p-empty" :name "No definitions yet"}]
   :isolation {:requested "dedicated-kernel" :observed "dedicated-kernel"}
   :services [{:name "db" :status "healthy"} {:name "web" :status "healthy"}] :verification "passed"
   :checks [{:scope "data" :check "schema" :status "pass" :evidenceRef "ev-1"} {:scope "network" :check "egress" :status "unrun" :missingReason "Probe not installed"}]
   :data (:data definition) :cost {:status "estimated" :amountUsd 1.5} :operations []
   :previews [{:previewId "pv-1" :status "active" :expiresAt "2026-01-15T12:30:00Z" :url "https://pv-1.preview.test/"}]
   :actions ["clone" "preview" "revoke-preview" "reset" "destroy"]})
