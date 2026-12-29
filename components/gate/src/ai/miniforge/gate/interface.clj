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
(ns ai.miniforge.gate.interface
  "Gate registry interface.

   Gates are validation checkpoints with check and repair functions.
   Each gate type registers via defmethod, providing:
   - :check - (fn [artifact ctx] -> {:passed? bool :errors [...]}
   - :repair - (fn [artifact errors ctx] -> {:success? bool :artifact ...})

   Usage:
     (get-gate :syntax)
     (check-gate :lint artifact ctx)
     (repair-gate :lint artifact errors ctx)"
  (:require
   [ai.miniforge.gate.decide :as decide]
   [ai.miniforge.gate.grant :as grant]
   [ai.miniforge.gate.messages :as messages]
   ;; Require implementations for side effects
   [ai.miniforge.gate.syntax]
   [ai.miniforge.gate.lint]
   [ai.miniforge.gate.load]
   [ai.miniforge.gate.format]
   [ai.miniforge.gate.test]
   [ai.miniforge.gate.policy]
   [ai.miniforge.gate.codex-consultation]
   [ai.miniforge.gate.stale-references.check]
   [ai.miniforge.gate.precommit-discipline]
   [ai.miniforge.gate.behavioral]
   [ai.miniforge.gate.opsv]
   ;; Phase-scoped pack gates (:policy-verify / :policy-review), registered
   ;; for side effects so apply-gate-validation can resolve them per phase.
   [ai.miniforge.gate.policy-pack]
   ;; Injects the mechanical tool gates into the policy-pack capability
   ;; registry on load, so pack-gate evaluation sees :lint/:format/:syntax/
   ;; :no-secrets capabilities without an explicit caller.
   [ai.miniforge.gate.capabilities]
   [ai.miniforge.event-stream.interface :as events]
   [ai.miniforge.gate.event-context :as event-context]
   [ai.miniforge.gate.git-change :as git-change]
   [ai.miniforge.gate.no-secrets :as no-secrets]
   [ai.miniforge.gate.registry :as registry]
   [ai.miniforge.gate.result :as check-result]
   [ai.miniforge.gate.schema :as gate-schema]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

;; Re-export registry functions
(def ^{:stratum 0} get-gate
  "Get gate implementation for a keyword.

   Arguments:
     gate-kw - Gate keyword like :syntax, :lint, :tests-pass

   Returns:
     Gate map with :name, :check, :repair"
  registry/get-gate)

(def ^{:stratum 0} register-gate!
  "Track a gate as registered."
  registry/register-gate!)

(def ^{:stratum 0} list-gates
  "List all registered gate types.

   Returns:
     Set of gate keywords"
  registry/list-gates)

(defn ^{:stratum 0} outgoing-secrets
  "The :no-secrets check over CTX's worktree alone, with no artifact: its
   working changes and the commits since the task base, i.e. what a
   commit or push from it would publish. Same result shape as a gate
   check; emits no gate event, since no phase gate is running."
  [ctx]
  (no-secrets/check-no-secrets {} ctx))

(def ^{:stratum 0} secrets-detected-message
  "(secrets-detected-message locations): the text of the :no-secrets
   gate's :secrets-detected error for its :locations, each
   {:file :line :commit}, as the gate writes it."
  no-secrets/detected-message)

(def ^{:stratum 0} change-diff
  "(change-diff artifact ctx paths): CTX's checkout's diff of PATHS
   against the base every gate measures the change from, for files that
   base already had, read where the checkout is. Nil when there is none."
  git-change/base-diff)

(def ^{:stratum 0} capsule-file-head
  "(capsule-file-head ctx path max-bytes): at most MAX-BYTES plus one byte
   of PATH in a governed CTX's capsule checkout, so a cut is detectable, or
   nil when it is not a regular file that resolves inside the checkout or
   cannot be read there (`git-change/capsule-file-head`)."
  git-change/capsule-file-head)

(def ^{:stratum 0} capsule-file-bytes
  "(capsule-file-bytes ctx path max-bytes): the same read as
   `capsule-file-head`, as the bytes PATH holds rather than their decoded
   text, so a caller counts what was read (`git-change/capsule-file-bytes`)."
  git-change/capsule-file-bytes)

(def ^{:stratum 0} base64-head
  "A POSIX sh read of at most $2 bytes of the file given as its last
   argument, written in base64; it exits 0 only when head and base64 both
   do (`git-change/base64-head`)."
  git-change/base64-head)

(def ^{:stratum 0} decode-base64
  "(decode-base64 out): the bytes `base64-head`'s output encodes, or nil
   when it does not decode (`git-change/decode-base64`)."
  git-change/decode-base64)

;;------------------------------------------------------------------------------ Layer 0.5
;; Gate result predicates
(def ^{:stratum 0 :malli/schema [:=> [:cat [:maybe :map]] :boolean]} passed?
  "Check if a gate result passed. Accepts the legacy `:passed?` shape
   and the canonical `response/success` / `response/error` shape; see
   `ai.miniforge.gate.result/passed?`, the one reader every gate-result
   consumer shares.

   Returns: boolean"
  check-result/passed?)

;; Gate operations
(defn ^{:stratum 0} emit-gate-event!
  "Emit a gate lifecycle event when the context carries an event stream."
  [ctx gate-kw event-type & [extra extra2]]
  (try
    (when-let [stream (get ctx :event-stream)]
      (let [constructor (case event-type
                          :started events/gate-started
                          :passed events/gate-passed
                          :failed events/gate-failed)]
        (events/publish! stream (constructor stream (event-context/workflow-id ctx)
                                             gate-kw extra extra2))))
    (catch Exception _ nil)))

(defn- ^{:stratum 0} repair-succeeded?
  "True when a repair result indicates success in either accepted shape:
   the legacy `:success? bool` or the canonical `response/success`."
  [result]
  (cond
    (contains? result :success?) (boolean (:success? result))
    (response/success? result)   true
    :else                        false))

(def ^{:stratum 0} gates->envelope
  "Phase-level DecisionEnvelope from a check-gates result (Ariadne 1d)."
  decide/gates->envelope)

(def ^{:stratum 0} decision-allowed?
  "True when an envelope's decision is not :deny."
  decide/allowed?)

(def ^{:stratum 0} decide
  "The fail-closed kernel: classified violations + pins -> envelope.
   The 3-arity form also takes an `execution-grant/authorize` result,
   so a grant breach denies through the same derivation (Ariadne 2b)."
  decide/decide)

(def ^{:stratum 0} grant->reasons
  "Translate an `execution-grant/authorize` result into envelope
   reasons; nil (no grant required) yields none."
  grant/reasons)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} failed?
  "Check if a gate result failed. See `passed?` for accepted shapes."
  {:malli/schema [:=> [:cat [:maybe :map]] :boolean]}
  [result]
  (not (passed? result)))

(defn ^{:stratum 1} check-gate
  "Run gate check on an artifact.

   Arguments:
     gate-kw  - Gate keyword
     artifact - Artifact to validate
     ctx      - Execution context

   Returns:
     {:passed? bool :errors [...] :gate gate-kw}"
  {:malli/schema [:=> [:cat :keyword :any [:maybe :map]] gate-schema/CheckResult]}
  [gate-kw artifact ctx]
  (let [{:keys [check]} (get-gate gate-kw)
        start-ms (System/currentTimeMillis)]
    (emit-gate-event! ctx gate-kw :started)
    (try
      (let [result (check artifact ctx)
            result (assoc result :gate gate-kw)]
        (if (passed? result)
          (emit-gate-event! ctx gate-kw :passed (- (System/currentTimeMillis) start-ms))
          (emit-gate-event! ctx gate-kw :failed (:errors result)
                            (when-let [e (:envelope result)]
                              {:envelope-id (:envelope/id e)})))
        result)
      (catch Exception ex
        (let [result {:passed? false
                      :gate gate-kw
                      :errors [{:type :check-error
                                :message (ex-message ex)
                                :data (ex-data ex)}]}]
          (emit-gate-event! ctx gate-kw :failed (:errors result))
          result)))))

(defn ^{:stratum 1} repair-gate
  "Attempt to repair gate failures.

   Arguments:
     gate-kw  - Gate keyword
     artifact - Artifact to repair
     errors   - Errors from check
     ctx      - Execution context

   Returns the gate's repair result (either `{:success? bool :artifact ...}`
   or a `response/success` map) with `:gate gate-kw` assoc'd on top."
  {:malli/schema [:=> [:cat :keyword :any :any [:maybe :map]] gate-schema/RepairResult]}
  [gate-kw artifact errors ctx]
  (let [{:keys [repair]} (get-gate gate-kw)]
    (if repair
      (try
        (let [result (-> (repair artifact errors ctx)
                         (assoc :gate gate-kw))]
          (if (repair-succeeded? result)
            (emit-gate-event! ctx gate-kw :passed)
            (emit-gate-event! ctx gate-kw :failed (:errors result)))
          result)
        (catch Exception ex
          (emit-gate-event! ctx gate-kw :failed [{:type :repair-error :message (ex-message ex)}])
          (schema/exception-failure :artifact ex {:gate gate-kw :artifact artifact})))
      (schema/failure :artifact {:message (messages/t :gate/no-repair-fn)}
                      {:gate gate-kw :artifact artifact}))))

;; Response chain support
(defn ^{:stratum 1} check-gates-chain
  "Run multiple gates on an artifact, returning a response chain.

   Arguments:
     gate-kws - Vector of gate keywords
     artifact - Artifact to validate
     ctx      - Execution context

   Returns:
     Response chain with each gate as an operation.

   Example:
     (check-gates-chain [:syntax :lint] artifact ctx)
     ;; => {:operation :gates
     ;;     :succeeded? true
     ;;     :response-chain [{:operation :syntax :succeeded? true ...}
     ;;                      {:operation :lint :succeeded? true ...}]}"
  [gate-kws artifact ctx]
  (reduce
   (fn [chain gate-kw]
     (let [{:keys [check]} (get-gate gate-kw)]
       (response/execute-with-handling
        chain
        gate-kw
        (fn [ex]
          (get (ex-data ex) :anomaly/category :anomalies.gate/check-failed))
        (fn []
          (let [result (check artifact ctx)]
            (if (passed? result)
              result
              (response/throw-anomaly! :anomalies.gate/validation-failed
                                       (messages/system-t :gate/validation-failed)
                                       {:errors (:errors result)})))))))
   (response/create :gates)
   gate-kws))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-gates
  "Run multiple gates on an artifact.

   Arguments:
     gate-kws - Vector of gate keywords
     artifact - Artifact to validate
     ctx      - Execution context

   Returns:
     {:passed? bool :results [...]}"
  {:malli/schema [:=> [:cat [:sequential :keyword] :any [:maybe :map]] gate-schema/ChecksResult]}
  [gate-kws artifact ctx]
  (let [results (mapv #(check-gate % artifact ctx) gate-kws)
        all-passed? (every? passed? results)]
    {:passed? all-passed?
     :results results
     :failed-gates (filterv failed? results)}))

;;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; List available gates
  (list-gates)
  ;; => #{:syntax :lint :tests-pass :coverage :no-secrets :precommit-discipline :behavioral ...}

  ;; Get a gate
  (get-gate :behavioral)

  ;; Check a gate
  (check-gate :behavioral
              {:event-stream/events [{:event/type :tool-call :tool "Write"}]}
              {:policy-packs [] :phase :observe})

  ;; Check multiple gates
  (check-gates [:syntax :behavioral] {:content "(defn foo [])"} {})

  ;; Check gates with response chain
  (def chain (check-gates-chain [:syntax :lint] {:content "(defn foo [])"} {}))
  (response/succeeded? chain)
  (response/operations chain)
  (response/first-failure chain)

  :leave-this-here)
