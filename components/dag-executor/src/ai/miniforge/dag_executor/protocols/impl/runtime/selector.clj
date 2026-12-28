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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.selector
  "Resolve a runtime descriptor from config + host state.

   Implements N11-delta §3 selection algorithm:
     1. Explicit `:runtime-kind` in config wins. Probe the runtime; if the
        probe fails, return an error. NEVER silently fall back when the
        user named a specific runtime — surfacing that the named runtime
        is missing is the whole point of allowing explicit configuration.
     2. No explicit kind: probe `probe-order` in sequence. First whose
        runtime-info probe returns `:available? true` is selected. The
        full probed list is returned alongside so the doctor can show the
        user every runtime it tried.
     3. Nothing available: return an error with the probed list. Callers
        can fall through to a non-OCI executor (e.g. worktree) if their
        contract allows."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [ai.miniforge.dag-executor.protocols.impl.runtime.selector-probe :as probe]
   [ai.miniforge.dag-executor.result :as result]))

;------------------------------------------------------------------------------ Layer 0

;; Selection
(def ^{:stratum 0} probe-order
  "Auto-probe order (`selector-probe/probe-order`)."
  probe/probe-order)

(defn- ^{:stratum 0} select-explicit
  "Resolve an explicit :runtime-kind. Fails loudly when the named runtime
   is unsupported or when its probe fails — never falls back."
  [config kind]
  (if-not (registry/supported? kind)
    (result/err :runtime/explicit-unsupported
                (messages/t :selector/explicit-unsupported {:kind kind})
                {:kind      kind
                 :supported (registry/supported-kinds)})
    (let [{:keys [descriptor probe-result]} (probe/probe-kind! config kind)]
      (if (:available? probe-result)
        (result/ok {:descriptor      descriptor
                    :kind            kind
                    :selection       :explicit
                    :runtime-version (:runtime-version probe-result)})
        (result/err :runtime/explicit-unavailable
                    (messages/t :selector/explicit-unavailable {:kind kind})
                    {:kind   kind
                     :reason (:reason probe-result)})))))

(defn- ^{:stratum 0} select-auto
  "Auto-probe selection per N11-delta §3 step 2, its probes ending by
   DEADLINE-MS when given."
  [deadline-ms]
  (let [{:keys [probed winner]} (probe/run-auto-probe deadline-ms)]
    (if winner
      (result/ok {:descriptor      (:descriptor winner)
                  :kind            (:kind winner)
                  :selection       :auto-probe
                  :runtime-version (:runtime-version (:probe-result winner))
                  :probed          probed})
      (result/err :runtime/none-available
                  (messages/t :selector/none-available)
                  {:probed probed}))))

;------------------------------------------------------------------------------ Layer 1

;; Entry point
(defn ^{:stratum 1} select-runtime
  "Resolve a runtime descriptor from `config`.

   Returns a result map. On success, `:data` carries:
     {:descriptor       <runtime descriptor>
      :kind             <runtime kind keyword>
      :selection        :explicit | :auto-probe
      :runtime-version  <string>
      :probed           [<per-kind summary>]   ; auto-probe only}

   Errors:
     :runtime/explicit-unsupported        — explicit kind is not :supported?
     :runtime/explicit-unavailable        — explicit kind probe failed
     :runtime/none-available              — auto-probe found nothing usable
     :runtime/executable-requires-kind    — :executable/:docker-path override
                                            given without :runtime-kind

   An executable-path override is only meaningful with an explicit
   :runtime-kind: auto-probe cannot tell which kind the binary is, so it
   would probe PATH defaults while the eventual descriptor applies the
   override — selection and execution could disagree (e.g. a :podman
   selection wearing a Docker binary). Fail loudly and make the caller
   disambiguate.

   Errors include a human-readable, localized message (via runtime messages);
   callers should still rely on :code/:data for structured handling.

   A :deadline-ms in `config`, a governed run's deadline, bounds every
   probe by the time left (`descriptor/runtime-info`)."
  [config]
  (let [kind     (:runtime-kind config)
        override (or (:executable config) (:docker-path config))]
    (cond
      kind     (select-explicit config kind)
      override (result/err :runtime/executable-requires-kind
                           (messages/t :selector/executable-requires-kind)
                           {:executable override})
      :else    (select-auto (:deadline-ms config)))))
