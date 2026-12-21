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
(ns ai.miniforge.agent-worker.lifecycle
  "One attempt through the worker contract: admit, preflight the explicitly
   selected worker (never another), record the submission, start; then
   session-checked inspect, input, cancel, artifacts and usage. Each
   session call first confirms the environment lease is still current."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.admission :as admission]
   [ai.miniforge.agent-worker.controller :as controller]
   [ai.miniforge.agent-worker.interface.protocol :as protocol]
   [ai.miniforge.agent-worker.refusal :as refusal]
   [ai.miniforge.agent-worker.schema :as schema]
   [ai.miniforge.agent-worker.session :as session]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as content-hash]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} worker-for [wc config] (get (:worker/workers wc) (:config/worker config)))

(defn- ^{:stratum 0} session-for
  [binding worker-kind native turn]
  (cond-> {:session/binding binding
           :session/worker worker-kind
           :session/native-id (:native/id native)
           :session/process-ref (:native/process-ref native)
           :session/turn turn}
    (:native/credential-id native) (assoc :session/credential-id (:native/credential-id native))))

(defn- ^{:stratum 0} may-still-run?
  "Whether `result` failed after it may have reached the environment
   (`:call/may-still-run?`), so the worker may have launched."
  [result]
  (true? (get-in result [:anomaly/data :call/may-still-run?])))

(defn- ^{:stratum 0} steered-session
  "`session`'s next turn, from the native references that turn launched."
  [session native]
  (cond-> (assoc (dissoc session :session/credential-id)
                 :session/native-id (or (:native/id native) (:session/native-id session))
                 :session/process-ref (:native/process-ref native)
                 :session/turn (inc (:session/turn session)))
    (:native/credential-id native) (assoc :session/credential-id (:native/credential-id native))))

(defn- ^{:stratum 0} unless-started
  "`record` with `result` as its start result when none is recorded, or
   when `result` is a session and the recorded one a failure. A retry of a
   definite credential refusal can also introduce dispatch uncertainty.
   Existing uncertainty survives failures and a session is never replaced."
  [result record]
  (let [recorded (:record/result record)]
    (if (or (nil? recorded)
            (and (anomaly/anomaly? recorded)
                 (or (not (anomaly/anomaly? result))
                     (and (true? (get-in recorded [:anomaly/data :call/retryable-before-dispatch?]))
                          (true? (get-in result [:anomaly/data :call/may-still-run?]))))))
      (assoc record :record/result result)
      record)))

(defn- ^{:stratum 0} recorded-turn
  "The session `record` holds for `steered`'s turn, which a concurrent
   recovery may have recorded first with other native references;
   `steered` when it holds none."
  [record steered]
  (or (some #(when (= (:session/turn steered) (:session/turn %)) %) (controller/turns record)) steered))

(defn- ^{:stratum 0} session-refusal
  [acting session record]
  (cond
    (not= (:acting/tenant-id acting) (get-in session [:session/binding :worker/tenant-id]))
    :anomalies.agent-worker/forged-tenant

    (not= (:acting/principal-id acting) (get-in session [:session/binding :worker/principal-id]))
    :anomalies.agent-worker/forged-principal

    (not= session (:record/result record))
    :anomalies.agent-worker/unknown-session))

(defn- ^{:stratum 0} turn-refusal
  "Why `session` cannot start another turn, or nil: the worker steers and can
   still enforce or observe the configured budget (checked before the worker
   is called), the turn is shown finished, and the bound spend grant still
   authorizes it."
  [wc acting grant session worker handle]
  (let [binding (:session/binding session)
        config (get-in (controller/record wc binding) [:record/submission :submission/config])
        capabilities (protocol/capabilities worker)
        steers? (= :steering/between-turns (:capabilities/steering capabilities))
        unbudgeted (when steers? (admission/budget-refusal grant config capabilities))
        status (when (and steers? (nil? unbudgeted)) (protocol/inspect worker handle session))
        state (:status/state status)]
    (cond
      (not steers?) (refusal/reason-anomaly :anomalies.agent-worker/steering-unsupported {})
      unbudgeted (refusal/reason-anomaly unbudgeted {})
      (anomaly/anomaly? status) status
      (= :state/running state) (refusal/reason-anomaly :anomalies.agent-worker/turn-in-progress {})
      (not (contains? schema/finished-states state)) (refusal/reason-anomaly :anomalies.agent-worker/turn-unsettled {})
      :else (some-> (admission/grant-refusal grant acting binding config ((:worker/clock wc)))
                    (refusal/reason-anomaly {})))))

(defn- ^{:stratum 0} persisted
  "Persist what every turn of `session`'s attempt wrote, not only the
   latest turn: steering replaces the recorded session, so the earlier
   turns are reachable only through the record."
  [wc acting session worker handle]
  (let [sessions (controller/turns (controller/record wc (:session/binding session)))
        paths (into [] (comp (mapcat (partial protocol/artifact-paths worker handle)) (distinct)) sessions)]
    (env/persist-artifacts! (:env/controller handle) acting (:env/lease handle) paths)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} launch-refusal
  "Why a new submission cannot launch, in order: no such worker, environment
   not ready, preflight failed, then (current at launch) spend grant or budget."
  [wc acting grant handle submission]
  (let [binding (:submission/binding submission)
        config (:submission/config submission)
        worker (worker-for wc config)
        ready (when worker (env/readiness (:env/controller handle) acting (:env/lease handle)))
        failures (when (:readiness/ready? ready) (protocol/preflight worker handle))
        spend (when (and (:readiness/ready? ready) (empty? failures))
                (or (admission/grant-refusal grant acting binding config ((:worker/clock wc)))
                    (admission/budget-refusal grant config (protocol/capabilities worker))))]
    (cond
      (nil? worker) (refusal/reason-anomaly :anomalies.agent-worker/worker-unavailable {})
      (anomaly/anomaly? ready) ready
      (not (:readiness/ready? ready)) (refusal/reason-anomaly :anomalies.agent-worker/environment-not-ready {})
      (seq failures) (refusal/reason-anomaly :anomalies.agent-worker/worker-preflight-failed {:failures failures})
      spend (refusal/reason-anomaly spend {}))))

(defn- ^{:stratum 1} recovered-start
  "For a retry of an uncertain start: what that start launched, read under
   the current environment lease alone, since nothing new starts. A session
   it finds is recorded and returned; nil means nothing was launched; an
   anomaly leaves the start uncertain."
  [wc acting worker handle submission]
  (let [binding (:submission/binding submission)
        ready (when worker (env/readiness (:env/controller handle) acting (:env/lease handle)))
        native (when (:readiness/ready? ready) (protocol/recover worker handle submission 1 (:submission/prompt submission)))]
    (cond
      (nil? worker) (refusal/reason-anomaly :anomalies.agent-worker/worker-unavailable {})
      (anomaly/anomaly? ready) ready
      (not (:readiness/ready? ready)) (refusal/reason-anomaly :anomalies.agent-worker/environment-not-ready {})
      (anomaly/anomaly? native) native
      native (let [session (session-for binding (get-in submission [:submission/config :config/worker]) native 1)]
               (anomaly/let-ok [_ (controller/settle! wc binding (partial unless-started session))]
                 (:record/result (controller/record wc binding)))))))

(defn- ^{:stratum 1} launch
  "Start the attempt and record the outcome. A session already recorded, by
   a concurrent retry of an uncertain start, is kept and returned instead."
  [wc worker handle submission]
  (let [binding (:submission/binding submission)
        native (protocol/start! worker handle submission)
        result (if (anomaly/anomaly? native)
                 native
                 (session-for binding (get-in submission [:submission/config :config/worker]) native 1))]
    (anomaly/let-ok [_ (controller/settle! wc binding (partial unless-started result))]
      (:record/result (controller/record wc binding)))))

(defn- ^{:stratum 1} recovered-turn
  "For a steer after one that failed but may still have launched the next
   turn: that turn, read under the current lease alone since nothing new
   starts, recorded as the session and returned. nil when no steer is
   uncertain or it launched nothing, so the steer goes through every turn
   check and launches. A steer with other text is refused, since the turn
   may be running the first text; a failed read leaves the steer uncertain.
   A steer whose session the record no longer holds, after waiting for the
   environment, is refused before any uncertain turn is read."
  [wc session worker handle text]
  (let [binding (:session/binding session)
        record (controller/record wc binding)
        stale? (not= session (:record/result record))
        uncertain (:record/uncertain-turn record)
        same? (= (content-hash/content-hash text) (:turn/text-digest uncertain))
        native (when (and uncertain same? (not stale?))
                 (protocol/recover worker handle (:record/submission record) (:turn/number uncertain) text))
        steered (when (and native (not (anomaly/anomaly? native))) (steered-session session native))
        settled (when steered (controller/settle! wc binding #(controller/turn-settled % session steered nil false)))]
    (cond
      (anomaly/anomaly? settled) settled
      stale? (refusal/reason-anomaly :anomalies.agent-worker/unknown-session {})
      (nil? uncertain) nil
      (not same?) (refusal/reason-anomaly :anomalies.agent-worker/turn-uncertain {})
      steered (recorded-turn (controller/record wc binding) steered)
      :else native)))

(defn- ^{:stratum 1} with-session
  "Run `(f worker handle)` for a recorded session. `check` is `:check/ready`
   (a new turn: the environment must be ready), `:check/lease` (the lease
   must be current) or `:check/none` (artifacts: the environment allows them
   after expiry and checks the lease itself). A session whose worker is no
   longer registered is unavailable; no other worker stands in."
  [wc acting session check f]
  (let [binding (:session/binding session)
        worker (get (:worker/workers wc) (:session/worker session))
        refused (session-refusal acting session (controller/record wc binding))
        handle (controller/env-handle wc acting binding)
        ready (when-not (or refused (= :check/none check)) (env/readiness (:env/controller handle) acting (:env/lease handle)))]
    (cond
      refused (refusal/reason-anomaly refused {})
      (nil? worker) (refusal/reason-anomaly :anomalies.agent-worker/worker-unavailable {})
      (anomaly/anomaly? ready) ready
      (and (= :check/ready check) (not (:readiness/ready? ready)))
      (refusal/reason-anomaly :anomalies.agent-worker/environment-not-ready {})
      :else (f worker handle))))

(defn- ^{:stratum 1} next-turn
  "Start the next turn only for the call that reserved it; a competing call
   is refused, and so is one whose reservation found an uncertain steer with
   other text. A failed turn leaves the recorded session as it was; a
   started one returns the session recorded for that turn."
  [wc acting grant session worker handle text]
  (let [binding (:session/binding session)
        digest (content-hash/content-hash text)
        refused (turn-refusal wc acting grant session worker handle)
        new-reservation? (and (:worker/persist! wc) (nil? (:record/uncertain-turn (controller/record wc binding))))
        reservation (when-not refused (controller/reserve-turn! wc session digest))
        reserved? (true? reservation)
        submission (:record/submission (controller/record wc binding))
        native (when reserved? (protocol/send-input! worker handle submission session text))
        steered (when (and native (not (anomaly/anomaly? native))) (steered-session session native))
        uncertain (when (may-still-run? native) {:turn/number (inc (:session/turn session)) :turn/text-digest digest})
        other-text (get-in (controller/record wc binding) [:record/uncertain-turn :turn/text-digest])
        settled (when reserved? (controller/settle! wc binding #(controller/turn-settled % session steered uncertain new-reservation?)))]
    (cond
      refused refused
      (anomaly/anomaly? reservation) reservation
      (anomaly/anomaly? settled) settled
      (and (not reserved?) other-text (not= digest other-text)) (refusal/reason-anomaly :anomalies.agent-worker/turn-uncertain {})
      (not reserved?) (refusal/reason-anomaly :anomalies.agent-worker/turn-in-progress {})
      steered (recorded-turn (controller/record wc binding) steered)
      :else native)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start!
  "A recorded attempt reconciles on identity, binding and config alone; a
   new one launches only once `launch-refusal` passes. A retry of a start
   whose failure may still have launched first recovers what it launched
   (`recovered-start`), and only when it launched nothing passes
   `launch-refusal` and launches. A failed launch check re-reads the
   record, so an identical start that recorded meanwhile is reconciled
   rather than reported as that failure."
  [wc acting grant lease submission]
  (let [binding (:submission/binding submission)
        refused (or (admission/binding-refusal acting lease binding)
                    (admission/config-refusal binding (:submission/config submission)))
        live (when (and (:worker/persist! wc) (nil? refused)) (env/active-lease (:worker/environment wc) acting lease))
        lease-error (when (and (:worker/persist! wc) (nil? refused) (not (:environment/lease live)))
                      (if (anomaly/anomaly? live) live (refusal/reason-anomaly :anomalies.agent-worker/stale-lease {})))
        first-seen (when-not (or refused lease-error) (session/submission-decision (controller/record wc binding) submission))
        recorded (:record/result (controller/record wc binding))
        retry? (and (= :duplicate (:decision/kind first-seen))
                    (or (may-still-run? recorded)
                        (and (:worker/persist! wc)
                             (or (nil? recorded) (true? (get-in recorded [:anomaly/data :call/retryable-before-dispatch?]))))))
        handle (controller/env-handle wc acting binding)
        recovered (when retry? (recovered-start wc acting (worker-for wc (:submission/config submission)) handle submission))
        relaunch? (and retry? (nil? recovered))
        checked (when (or relaunch? (= :new (:decision/kind first-seen))) (launch-refusal wc acting grant handle submission))
        seen (if (and checked (not retry?)) (session/submission-decision (controller/record wc binding) submission) first-seen)
        blocked (when (or relaunch? (= :new (:decision/kind seen))) checked)
        decision (if (and (= :new (:decision/kind seen)) (nil? blocked)) (controller/claim! wc submission) seen)]
    (cond
      refused (refusal/reason-anomaly refused {})
      lease-error lease-error
      recovered recovered
      blocked blocked
      (anomaly/anomaly? decision) decision
      (or relaunch? (= :new (:decision/kind decision))) (launch wc (worker-for wc (:submission/config submission)) handle submission)
      (= :duplicate (:decision/kind decision)) (or (:record/result (controller/record wc binding))
                                                   (refusal/reason-anomaly :anomalies.agent-worker/start-in-flight {}))
      :else (refusal/reason-anomaly (:decision/reason decision) {}))))

(defn ^{:stratum 2} inspect
  [wc acting session]
  (with-session wc acting session :check/lease
    #(if (and (:worker/persist! wc) (:record/uncertain-turn (controller/record wc (:session/binding session))))
       (refusal/reason-anomaly :anomalies.agent-worker/turn-uncertain {})
       (protocol/inspect %1 %2 session))))

(defn ^{:stratum 2} send-input!
  [wc acting grant session text]
  (let [record (controller/record wc (:session/binding session))
        latest (:record/result record)
        replay? (and (:worker/persist! wc) (= session (peek (:record/earlier record)))
                     (= (content-hash/content-hash text) (:record/last-turn-digest record)))]
    (if replay?
      (with-session wc acting latest :check/ready (fn [_ _] latest))
      (with-session wc acting session :check/ready
        #(or (recovered-turn wc session %1 %2 text) (next-turn wc acting grant session %1 %2 text))))))

(defn ^{:stratum 2} request-cancel!
  [wc acting session]
  (with-session wc acting session :check/lease
    #(if (and (:worker/persist! wc) (:record/uncertain-turn (controller/record wc (:session/binding session))))
       (refusal/reason-anomaly :anomalies.agent-worker/turn-uncertain {})
       (protocol/request-cancel! %1 %2 session))))

(defn ^{:stratum 2} persist-artifacts!
  [wc acting session]
  (with-session wc acting session :check/none (partial persisted wc acting session)))

(defn ^{:stratum 2} usage
  [wc acting session]
  (with-session wc acting session :check/lease
    #(let [reported (protocol/usage %1 %2 session)] (cond-> reported (not (anomaly/anomaly? reported)) session/normalize-usage))))
