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
(ns ai.miniforge.worker-model.interface
  "API surface class 1. A trusted service dispatches a prepared native Codex model call."
  (:require
   [ai.miniforge.worker-model.binding :as binding]
   [ai.miniforge.worker-model.core :as core]
   [ai.miniforge.worker-model.schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Profile "Pinned model, destination, policy revision and input limit." schema/profile)

(def ^{:stratum 0} Ports "Trusted authority, effect-store and provider ports." schema/ports)

(def ^{:stratum 0} proposal
  "Build the exact spend proposal for a trusted profile, authenticated worker and input.
   The proposal retains the input digest. Prepare and sign it before calling invoke!.
   The spend grant must be bound to the exact effect ID."
  binding/proposal)

(def ^{:stratum 0} invoke!
  "Invoke an existing signed spend effect using the runtime's pinned profile.
   authenticate! receives credentials and effect ID. It establishes the audience-bound
   worker and loads the invocation grant ID independently from trusted state.
   That grant is separate from the one used to admit the worker session.
   current-lease! returns the live lease and expiry from the trusted controller.
   authorize! must affirm live policy, data eligibility and destination for the
   exact proposal and input at dispatch. generate! is the trusted provider adapter.
   Only confirmed text results are returned as text. Durable outcomes retain the
   provider reference and give a retry the original effect identity. The text-only
   adapter has no cost or token ceiling enforcement and refuses either ceiling."
  core/invoke!)

(comment ::trusted-model-invocation)
