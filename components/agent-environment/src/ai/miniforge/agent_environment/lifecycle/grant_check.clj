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
(ns ai.miniforge.agent-environment.lifecycle.grant-check
  "The live grant check a leased call makes, and the namespace key
   withdrawal that a definite denial of a keyed entry's grant triggers."
  (:require
   [ai.miniforge.agent-environment.admission :as admission]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.lifecycle.support :as support]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} lookup-thrown
  "The `grant-unavailable` anomaly for a grant lookup that threw `t` during
   a call, carrying `t` and whether the lookup left the thread interrupted,
   so that the call is settled before `t` goes on."
  [t grant-id interrupted?]
  (vary-meta (refusal/thrown-anomaly :anomalies.agent-environment/grant-unavailable {:grant/id grant-id} t)
             assoc ::thrown t ::interrupted? interrupted?))

(defn ^{:stratum 0} lookup-throwable
  "What a grant lookup threw during the call that returned `result`, or nil."
  [result]
  (::thrown (meta result)))

(defn- ^{:stratum 0} suppress!
  "Attach `failure` to `t` as suppressed, unless it is `t` itself, which
   `addSuppressed` refuses with an IllegalArgumentException."
  [^Throwable t failure]
  (when-not (identical? t failure) (.addSuppressed t failure)))

(defn- ^{:stratum 0} withdrawn?
  "True when the provider confirms it withdrew `entry`'s namespace key."
  [c entry]
  (let [withdraw (partial protocol/revoke-key! (support/provider c))
        target (controller/target entry)]
    (= :outcome/applied (support/uninterruptible #(support/answered withdraw target)))))

;------------------------------------------------------------------------------ Layer 1

;; Plain try: this component has no slingshot dependency (rule 211). What
;; settling throws must not hide the lookup's throwable, often an interrupt.
(defn ^{:stratum 1} rethrown-after!
  "`(settle)`'s value; when a grant lookup threw during the call that
   returned `result`, that throwable instead, thrown once `settle` has run,
   with anything else `settle` threw attached to it as suppressed, and with
   the interrupt flag set again when the lookup left it set, in case
   something since consumed it."
  [result settle]
  (if-let [t (lookup-throwable result)]
    (do (try (settle) (catch Throwable settling (suppress! t settling)))
        (when (::interrupted? (meta result)) (.interrupt (Thread/currentThread)))
        (throw t))
    (settle)))

;; Plain try: this component has no slingshot dependency (rule 211). No
;; provider call runs during the lookup, so what it throws is kept for
;; `leased` to throw on once the call is settled.
(defn ^{:stratum 1} caught-lookup
  "`support/live-grant` for a lookup during a call, with what it throws, an
   interrupt or an Error, returned as `lookup-thrown`'s refusal."
  [c grant-id]
  (try (support/live-grant c grant-id)
       (catch Throwable t (lookup-thrown t grant-id (.isInterrupted (Thread/currentThread))))))

(defn- ^{:stratum 1} after-denial
  "`reason`, the grant's refusal, once a keyed `entry`'s key is withdrawn,
   marked with the withdrawal's outcome; `key-revocation-uncertain` when
   the provider did not confirm it. Nil or an unkeyed entry passes through."
  [c entry reason]
  (cond
    (or (nil? reason) (not (admission/key-asked? (:entry/request entry)))) reason
    (withdrawn? c entry) (vary-meta (refusal/reason-anomaly reason {}) assoc ::controller/withdrawal :outcome/applied)
    :else (let [failure (refusal/reason-anomaly :anomalies.agent-environment/key-revocation-uncertain {:grant/reason reason})]
            (vary-meta failure assoc ::controller/withdrawal :outcome/uncertain))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} authority-refusal
  "Nil when `operation` runs under no live grant, or when the grant that
   authorized `entry` still authorizes `acting` for its request now; else
   the refusal reason, or the anomaly when the authority cannot be read.
   Checked at each call, so a revoked grant refuses even a call queued
   before the revocation. A definitive denial on a keyed entry also
   withdraws its binding. A lookup failure alone cannot establish
   revocation. The grant is read by `lookup`, `support/live-grant` unless
   given."
  ([c operation acting entry] (authority-refusal c operation acting entry support/live-grant))
  ([c operation acting entry lookup]
   (let [effect (get admission/operation-effects operation)
         grant (when effect (lookup c (:entry/grant-id entry)))]
     (cond
       (nil? effect) nil
       (anomaly/anomaly? grant) grant
       :else (after-denial c entry (admission/grant-refusal effect grant acting (:entry/request entry) (support/now c)))))))
