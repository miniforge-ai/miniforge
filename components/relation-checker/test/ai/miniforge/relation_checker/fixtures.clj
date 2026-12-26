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
(ns ai.miniforge.relation-checker.fixtures)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} reader [:roles/reader 1])

(def ^{:stratum 0} developer [:roles/developer 1])

(def ^{:stratum 0} issuer "example.invalid")

(def ^{:stratum 0} tenant (random-uuid))

(def ^{:stratum 0} project (random-uuid))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} policy
  {:revision 1
   :limits {:depth 2 :fan-out 2 :work 16}
   :sets {reader {:kind :sandbox/environment :includes #{} :allow #{:sandbox/read} :own #{} :deny #{}}
          developer {:kind :sandbox/environment :includes #{reader} :allow #{} :own #{:sandbox/exec} :deny #{}}}
   :bindings {[tenant issuer "dev"] [{:project project :set developer}]}})
