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
(ns ai.miniforge.gate.capabilities
  "Inject the mechanical checks into the policy-pack capability registry.
   policy-pack cannot require the gates without a cycle (gate depends on
   it), so this gate-layer ns registers each check through
   `policy-pack/register-capability!`. It requires the gate registry and
   implementations directly, not gate.interface, which loads this ns."
  (:require
   ;; Require implementations for side effects (gate registration), so the
   ;; gates are available when the capabilities run them — independent of load order.
   [ai.miniforge.gate.syntax]
   [ai.miniforge.gate.lint]
   [ai.miniforge.gate.format]
   [ai.miniforge.gate.policy]
   [ai.miniforge.gate.capabilities.format :as format-check]
   [ai.miniforge.gate.capabilities.gates :as gates]
   [ai.miniforge.gate.messages :as messages]
   [ai.miniforge.policy-pack.interface :as policy-pack]))

;------------------------------------------------------------------------------ Layer 0

;; Injection
(def ^{:stratum 0} ^:private mechanical-capabilities
  "Capability keyword -> {:meta {...} :check fn} for the mechanical tool
   gates. Injected into the policy-pack registry by
   `register-mechanical-capabilities!`."
  {:lint       {:meta  {:tool :declared-linters
                        :class :deterministic
                        :description (messages/t :capability/lint-description)}
                :check gates/check-lint}
   :format     {:meta  {:tool :formatter
                        :class :deterministic
                        :description (messages/t :capability/format-description)}
                :check format-check/check-format}
   :syntax     {:meta  {:tool :reader
                        :class :deterministic
                        :description (messages/t :capability/syntax-description)}
                :check gates/check-syntax}
   :no-secrets {:meta  {:tool :policy-gate
                        :class :deterministic
                        :description (messages/t :capability/no-secrets-description)}
                :check gates/check-no-secrets}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} register-mechanical-capabilities!
  "Inject the mechanical tool gates into the policy-pack capability registry.

   Idempotent: each call (re)registers :lint, :format, :syntax and
   :no-secrets. Returns the set of capability keywords now available."
  []
  (doseq [[capability-kw entry] mechanical-capabilities]
    (policy-pack/register-capability! capability-kw entry))
  (policy-pack/list-capabilities))

;------------------------------------------------------------------------------ Layer 2

(defonce ^{:stratum 2} ^{:doc "Ensures mechanical capabilities are registered exactly once
   at namespace load, so pack-gate evaluation sees them without an explicit
   caller. Callers may still invoke `register-mechanical-capabilities!`
   directly; it is idempotent."}
  ensure-registered
  (register-mechanical-capabilities!))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (register-mechanical-capabilities!)
  (policy-pack/capability-available? :lint)
  :leave-this-here)
