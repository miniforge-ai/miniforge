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
(ns ai.miniforge.gate.capabilities.violation
  "A gate's result as a policy-pack capability violation (N4 §3.1), and a
   registered gate run as a capability check."
  (:require
   [ai.miniforge.gate.messages :as messages]
   [ai.miniforge.gate.registry :as registry]
   [ai.miniforge.response.interface :as response]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} gate-failed?
  "True when a gate result indicates failure. Mirrors
   `gate.interface/passed?`: accepts the legacy `:passed?` shape and the
   canonical `response/success` / `response/error` shapes."
  [result]
  (cond
    (contains? result :passed?) (not (boolean (:passed? result)))
    (response/success? result)  false
    (response/error? result)    true
    :else                       true))

(defn- ^{:stratum 0} unfinished-reason
  "Why the checks behind ERRORS never finished (their `:check/unfinished`
   texts), when every one of them is such a check's; nil otherwise."
  [errors]
  (when (and (seq errors) (every? :check/unfinished errors))
    (str/join " " (map :check/unfinished errors))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} gate-result->violation
  "Adapt a gate result into the policy-pack capability violation shape, or
   nil when the gate passed. `capability` keys the violation; `artifact`
   supplies the path. Preserves diagnostics from BOTH the legacy
   `{:errors [...]}` shape and the canonical `response/error` shape (whose
   detail lives under `:error`), so response-based gates don't lose their
   message/data. The message names the first error that says something about
   the artifact; when none does, `:check/unfinished` says why."
  [capability gate-result artifact]
  (when (gate-failed? gate-result)
    (let [errors (vec (or (seq (:errors gate-result))
                          (when (response/error? gate-result)
                            [{:message (get-in gate-result [:error :message])
                              :data    (get-in gate-result [:error :data])}])))
          unfinished (unfinished-reason errors)
          named      (or (first (remove :check/unfinished errors)) (first errors))]
      (cond-> {:type          :capability
               :capability    capability
               :matches       errors
               :artifact-path (or (:artifact/path artifact) (:path artifact))
               :message       (messages/t :capability/failed
                                          {:capability (name capability)
                                           :detail     (or (:message named)
                                                           (messages/t :capability/violation-fallback))})}
        unfinished (assoc :check/unfinished unfinished)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-gate-capability
  "Run the named `gate-kw` gate's `:check` on `artifact`/`context` and adapt
   the result into a capability violation (or nil on pass). Tagged
   `capability` for the violation shape.

   A gate check that throws is converted into a failing gate-result here (the
   raw `:check` lacks the try/catch that `gate.interface/check-gate` provides),
   so a tool/IO/misconfiguration error surfaces as a fail-loud violation —
   data, not an exception escaping rule evaluation."
  [capability gate-kw artifact context]
  (let [{:keys [check]} (registry/get-gate gate-kw)
        result          (try
                          (check artifact context)
                          (catch Exception e
                            {:passed? false
                             :errors  [{:message (messages/t :capability/gate-threw
                                                             {:gate      (name gate-kw)
                                                              :exception (ex-message e)})}]}))]
    (gate-result->violation capability result artifact)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (gate-result->violation :lint {:passed? false :errors [{:message "x"}]} {:artifact/path "a.clj"})
  :leave-this-here)
