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

(def ^{:private true :stratum 0} apollo {:id "p-apollo" :name "Apollo"})

(def ^{:stratum 0} hidden-project {:id "p-hidden" :name "Hidden project"})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} environment
  {:environmentId "env-1" :name "checkout-fix" :project apollo :definition "billing-app 1.4.0" :owner {:name "Ada"}
   :state "ready" :access "active" :cleanup "none" :expiresAt "2026-01-15T14:00:00Z" :observedAt "2026-01-15T11:59:30Z"})
