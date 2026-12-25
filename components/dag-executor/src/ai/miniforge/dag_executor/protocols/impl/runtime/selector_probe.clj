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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.selector-probe
  "The runtime probes behind `selector/select-runtime` (N11-delta §3): one
   kind's probe, and the auto-probe over the supported probe order. A
   :deadline-ms in the config, a governed run's deadline, bounds every
   probe by the time left (`descriptor/runtime-info`)."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]))

;------------------------------------------------------------------------------ Layer 0

;; Probe — single-kind helper used by both explicit and auto paths
(def ^{:stratum 0} probe-order
  "Auto-probe order. Podman first as the OSS-preferred default per
   N11-delta; Docker second for compatibility; nerdctl is :supported?
   false today and is filtered out at probe time."
  [:podman :docker :nerdctl])

(defn ^{:stratum 0} probe-kind!
  "Build a descriptor for `kind` from `config` and run the runtime-info
   probe, ending by the config's :deadline-ms when it has one. Returns
   {:kind :descriptor :probe-result} so callers can surface every part
   (the descriptor for the chosen runtime, the probe-result for the
   doctor's per-kind report).

   The explicit-selection path passes the caller's full config so overrides
   like :executable reach the probe; the auto-probe path passes only the
   deadline — an :executable override is per-kind and has no meaning when
   several kinds are being tried."
  [config kind]
  (let [d            (descriptor/make-descriptor (assoc config :runtime-kind kind))
        probe-result (if-let [deadline-ms (:deadline-ms config)]
                       (descriptor/runtime-info d deadline-ms)
                       (descriptor/runtime-info d))]
    {:kind         kind
     :descriptor   d
     :probe-result probe-result}))

(defn ^{:stratum 0} probe-summary
  "Compact map describing a single probe outcome — the shape the doctor
   command renders. Strips the descriptor itself so logs/output stay
   small; callers that need the descriptor get it from the chosen entry."
  [{:keys [kind probe-result]}]
  {:kind            kind
   :available?      (boolean (:available? probe-result))
   :runtime-version (:runtime-version probe-result)
   :reason          (:reason probe-result)})

;------------------------------------------------------------------------------ Layer 1

;; Probe order
(defn ^{:stratum 1} supported-probe-order
  "probe-order filtered to runtimes the registry currently supports.
   Phase 3 ships [:podman :docker]; nerdctl is filtered out until Phase 4+."
  []
  (filterv registry/supported? probe-order))

;------------------------------------------------------------------------------ Layer 2

;; Auto-probe
(defn ^{:stratum 2} run-auto-probe
  "Walk the supported probe-order, building a per-kind summary list, each
   probe ending by DEADLINE-MS when given. Returns {:probed [...] :winner
   {...|nil}} where :winner is the first summary with :available? true
   plus the descriptor."
  [deadline-ms]
  (let [probes  (mapv #(probe-kind! {:deadline-ms deadline-ms} %) (supported-probe-order))
        probed  (mapv probe-summary probes)
        winner  (some (fn [{:keys [probe-result] :as p}]
                        (when (:available? probe-result) p))
                      probes)]
    {:probed probed :winner winner}))
