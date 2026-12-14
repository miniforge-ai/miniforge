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
(ns ai.miniforge.agent-environment.lifecycle.judge
  "The readiness judge for one leased environment: snapshots of its state
   and declared checks, read and run through the provider, classified with
   the requester's command exit code, until one is ready or the bounds end.
   With a `:spans!` port, each call, snapshot, read, check and pause is
   timed on the controller's clock as a latency span, and the spans and a
   summary of the call go to `:spans!` after its receipt."
  (:require
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.judge-settings :as settings]
   [ai.miniforge.agent-environment.lifecycle.grant-check :as grant-check]
   [ai.miniforge.agent-environment.lifecycle.support :as support]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.latency.interface :as latency]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} observed-for
  "`state` when it reads the leased environment, by UID and by `target`'s
   namespace. Another UID is `uid-mismatch`, refused: the namespace was
   replaced. The right UID under another namespace is `namespace-mismatch`,
   a fault: the provider read another place, and endpoints built from it
   would send callers to another namespace."
  [lease target state]
  (cond
    (anomaly/anomaly? state) state
    (not= (:lease/environment-uid lease) (:observed/environment-uid state))
    (refusal/reason-anomaly :anomalies.agent-environment/uid-mismatch
                            {:observed/environment-uid (:observed/environment-uid state)})
    (not= (:target/namespace target) (:observed/namespace state))
    (refusal/reason-anomaly :anomalies.agent-environment/namespace-mismatch
                            {:observed/namespace (:observed/namespace state)})
    :else state))

(defn- ^{:stratum 0} untimed [_fields thunk] (thunk))

(defn- ^{:stratum 0} batch
  "What `:spans!` receives for one call: `spans`, the call's `span` with
   its snapshot count and the reason that ended it, if any, then the
   summary of its reads, checks and pauses."
  [span spans ended]
  (let [reason (if (anomaly/anomaly? ended)
                 (or (anomaly/subtype ended) (:anomaly/type ended))
                 (:readiness/reason ended))
        snapshot? #(= :judge/snapshot (:span/name %))
        call (assoc span :span/attributes (cond-> {:judge/snapshots (count (filter snapshot? spans))}
                                            reason (assoc :judge/reason reason)))]
    (conj spans call (latency/summary call (remove snapshot? spans)))))

;; Plain try: this component has no slingshot dependency (rule 211). The telemetry sink is a boundary.
(defn ^{:stratum 0} spans-sent!
  "Hand a call's `spans`, when it timed any, to `c`'s `:spans!`. A throw or
   an anomaly from it is counted in the controller's telemetry failures,
   with the last one kept, and goes no further. Returns nil."
  [c spans]
  (let [answer (when (seq spans)
                 (try ((:controller/spans! c) spans)
                      (catch Throwable t (refusal/thrown-anomaly :anomalies.agent-environment/spans-refused {} t))))]
    (when (anomaly/anomaly? answer)
      (swap! (:controller/telemetry-failures c)
             #(-> % (update :telemetry/failures inc) (assoc :telemetry/last answer))))
    nil))

;; Plain try: this component has no slingshot dependency (rule 211). A throw is caught only to name it in
;; the call's spans as `leased` receipts it, then thrown on to `leased`.
(defn- ^{:stratum 0} recorded
  "`(run)`'s value, kept in `result`; for a throw, the reason `leased` receipts it under, kept as an
   anomaly, then the throw."
  [result run]
  (try (vreset! result (run))
       (catch Throwable t
         (vreset! result (refusal/reason-anomaly (support/thrown-reason t) {}))
         (throw t))))

;; Plain try: this component has no slingshot dependency (rule 211). Only a span that fails to close
;; after the call returned a grant lookup's throwable is caught, so that throwable stays primary.
(defn- ^{:stratum 0} span-closed
  "`(timed)`'s value: the call, timed as a span, its value kept in
   `result`. When the span fails to close after the call returned a grant
   lookup's throwable, the call's value instead, with the failure attached
   to that throwable as suppressed, so `leased` settles the call and
   throws the throwable on. Any other failure goes on."
  [result timed]
  (try (timed)
       (catch Throwable failure
         (if-let [t (grant-check/lookup-throwable @result)]
           (do (grant-check/suppress! t failure) @result)
           (throw failure)))))

(defn- ^{:stratum 0} verdict-call
  "A verdict as the call's value, its reason on the receipt; an anomaly as is."
  [verdict]
  (if (anomaly/anomaly? verdict) verdict {:call/value verdict :call/steps [] :call/reason (:readiness/reason verdict)}))

(defn- ^{:stratum 0} refusal-now
  "Nil while `acting` may still judge `lease`'s environment, read afresh;
   else the refusal, as an anomaly marked as the controller's own. A grant
   lookup that throws is `grant-check/caught-lookup`'s refusal; a throw
   elsewhere in the check goes on, as any throw from the call does."
  [c acting lease]
  (let [checked #(support/entry-check c :environment/judge acting lease)
        {:keys [entry refusal]} (checked)
        authority #(grant-check/authority-refusal c :environment/judge acting entry grant-check/caught-lookup)
        reason (or refusal (authority) (:refusal (checked)))]
    (some-> (if (keyword? reason) (refusal/reason-anomaly reason {}) reason) refusal/as-refusal)))

(defn- ^{:stratum 0} retry?
  "Whether a not-ready `verdict` from snapshot `attempt` leaves an attempt, and more time than the pause.
   A command exit other than nil or 0 fails every snapshot, so its verdict is never retried."
  [c deadline exit-code verdict attempt]
  (let [{:judge/keys [max-attempts retry-interval-seconds]} (:controller/judge c)
        left (- deadline (inst-ms (support/now c)))]
    (and (false? (:readiness/ready? verdict))
         (contains? #{nil 0} exit-code)
         (< attempt max-attempts)
         (> left (settings/millis retry-interval-seconds left)))))

(defn- ^{:stratum 0} with-result
  "`results` with `check`'s, run for its timeout or what is left before
   `deadline`; none from the deadline on. A provider anomaly ends the snapshot."
  [c time! target deadline results check]
  (let [left (- deadline (inst-ms (support/now c)))
        result (when (pos? left)
                 (time! {:span/name :judge/check :span/parent :judge/snapshot
                         :span/attributes (select-keys check [:check/name :check/kind])}
                        #(protocol/run-check! (support/provider c) target check
                                              (settings/millis (:check/timeout-seconds check) left))))]
    (cond
      (not (pos? left)) (reduced results)
      (anomaly/anomaly? result) (reduced result)
      :else (conj results result))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} timer
  "Times a thunk as the span `fields` on `c`'s clock, for snapshot `attempt`;
   keeps the span in `spans` as it ends, a part that threw too, and returns
   the thunk's value or throws what it threw. Without `:spans!` nothing is
   timed: the thunk runs as it is."
  [c spans attempt]
  (if-not (:controller/spans! c)
    untimed
    (fn [fields thunk]
      (latency/timed #(inst-ms (support/now c)) #(vswap! spans conj %)
                     (assoc-in fields [:span/attributes :judge/attempt] attempt) thunk))))

(defn- ^{:stratum 1} after-pause
  "Nil to take another snapshot after the pause; else what ends the call:
   the refusal a fresh check gives, as after a cancel or a revoked grant,
   or `verdict` when the pause was cut short or no time is left to read."
  [c time! acting lease deadline verdict]
  (let [interval (get-in c [:controller/judge :judge/retry-interval-seconds])]
    (if (time! {:span/name :judge/pause :span/parent :judge/call}
               #((:controller/sleep! c) (settings/millis interval Long/MAX_VALUE)))
      (or (refusal-now c acting lease) (when-not (< (inst-ms (support/now c)) deadline) verdict))
      verdict)))

(defn- ^{:stratum 1} snapshot
  "One verdict, or the anomaly that stopped it. State is read first, within
   what is left before `deadline`, so no check runs once the provider
   reports another environment; with nothing left, it is not read."
  [c time! lease target declaration exit-code deadline]
  (anomaly/let-ok [left (- deadline (inst-ms (support/now c)))
                   state (if (pos? left)
                           (observed-for lease target
                                         (time! {:span/name :judge/observe :span/parent :judge/snapshot}
                                                #(protocol/observe-state (support/provider c) target left)))
                           (refusal/reason-anomaly :anomalies.agent-environment/observe-timeout {:timeout-ms 0}))
                   results (reduce (partial with-result c time! target deadline) [] (:declaration/checks declaration))]
    (readiness/classify declaration {:evidence/observed state
                                     :evidence/results results
                                     :evidence/command-exit-code exit-code})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} judged
  "The call for `leased`: snapshots until one is ready, the attempts are
   spent, or too little time is left for a pause and another; the last
   verdict, or what ended the call. Its checks end at the declaration's
   timeout, capped by the controller's. With `:spans!`, the call is timed
   and its spans and summary are put in `telemetry` for `spans-sent!`, also
   when a provider call throws: the spans that ended before it are kept,
   and the part that threw, with the spans around it, ends at the throw
   marked `:span/outcome :threw`. The call span and summary name the
   reason `leased` receipts the throw under. The throw then goes on to
   `leased`."
  [c acting lease target declaration exit-code telemetry]
  (let [cap (get-in c [:controller/judge :judge/max-timeout-seconds])
        seconds (min (:declaration/timeout-seconds declaration) cap)
        start (inst-ms (support/now c))
        deadline (+ start (settings/millis seconds (- Long/MAX_VALUE start)))
        spans (volatile! [])
        run (fn []
              (loop [attempt 1]
                (let [time! (timer c spans attempt)
                      verdict (time! {:span/name :judge/snapshot :span/parent :judge/call}
                                     #(snapshot c time! lease target declaration exit-code deadline))
                      ended (if (retry? c deadline exit-code verdict attempt)
                              (after-pause c time! acting lease deadline verdict)
                              verdict)]
                  (if ended ended (recur (inc attempt))))))]
    (if (:controller/spans! c)
      (let [result (volatile! nil)]
        (verdict-call (span-closed result (fn [] (latency/timed #(inst-ms (support/now c))
                                                                #(vreset! telemetry (batch % @spans @result))
                                                                {:span/name :judge/call} #(recorded result run))))))
      (verdict-call (run)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (settings/millis Long/MAX_VALUE 1000)
  :rcf)
