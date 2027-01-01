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
(ns ai.miniforge.agent-environment.fake
  "An in-memory provider for contract tests and fake-backed pilots. Options
   inject faults: `:fake/fail-step` stops provisioning at that step after
   the earlier ones apply, `:fake/uncertain-deletes?` leaves deletes
   unconfirmed, `:fake/probe-failures` fails the live probe, which first
   calls `:fake/probe-fn` with the request when given, `:fake/exec-fn`
   scripts exec results, `:fake/clock` supplies the current Instant for
   private input (default: system time), `:fake/omit-uid?` creates the namespace but never
   reports its UID, `:fake/workload-uid` supplies a workload create receipt,
   `:fake/uncertain-steps?` reports the steps it applied as
   uncertain, and `:fake/recreated-after-provision?` has an outside actor
   recreate it at once, and `:fake/no-steps?` answers cancel and delete with
   no steps. A namespace that already exists fails its create, as an API
   server's does. For readiness, `:fake/observed-fn` maps the fake's read
   of an empty, ready environment to the one it reports and checks run
   against; a command or image check runs through the exec function. A
   read takes `:fake/observe-ms` (default 0), spent through `:fake/wait!`
   (default: the thread sleeps), and stops at its timeout when longer.
   Unless `:fake/exec-fn` is given, a `sleep N` command check spends N
   seconds through `:fake/wait!` too, stopping at its budget as timed out;
   an exec never waits. A read or check interrupted returns an anomaly, the
   check's marked as one whose end was unseen, with the interrupt flag set
   again."
  (:require
   [ai.miniforge.agent-environment.fake.world :as world]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.refusal :as refusal])
  (:import (java.time Duration Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} private-input! [state target command ^Instant until opts]
  (let [clock (get opts :fake/clock #(Instant/now))
        start (System/nanoTime)
        ms (min (:exec/timeout-ms command) (.toMillis (Duration/between (clock) until)))
        end (+ start (* ms 1000000))
        active? #(and (not (.isInterrupted (Thread/currentThread))) (< (System/nanoTime) end)
                      (.isBefore ^Instant (clock) until))
        refused (refusal/reason-anomaly :anomalies.agent-environment/environment-not-ready {})
        run! (get opts :fake/exec-fn world/echo)]
    (if (active?)
      (let [pending (atom true)
            ;; Closing the start gate wins only before dispatch. An interrupt
            ;; cannot prove a callback has stopped once it crossed that gate.
            uncertain #(if (compare-and-set! pending true false)
                         refused
                         (assoc-in refused [:anomaly/data :call/may-still-run?] true))
            job (future (when (and (active?) (compare-and-set! pending true false))
                          (world/running! state target command run!)))]
        (try
          (let [answer (deref job (max 0 (quot (- end (System/nanoTime)) 1000000)) nil)]
            (if (and answer (active?)) answer (uncertain)))
          (catch InterruptedException _
            (.interrupt (Thread/currentThread))
            (uncertain))
          (finally (future-cancel job))))
      refused)))

(defn ^{:stratum 0} replace-uid!
  "Recreate `namespace` under a new UID and without this controller's
   generation, as an outside actor reusing the name would."
  [provider namespace]
  (swap! (:state provider) world/recreated namespace))

(defn ^{:stratum 0} key-revoked? [provider namespace]
  (true? (get-in @(:state provider) [namespace :key-revoked?])))

(defn ^{:stratum 0} commands
  "Every command exec'd in `namespace`, in order."
  [provider namespace]
  (get-in @(:state provider) [namespace :commands] []))

(defn ^{:stratum 0} checks
  "Every readiness check run in `namespace`, in order."
  [provider namespace]
  (get-in @(:state provider) [namespace :checks] []))

(defn ^{:stratum 0} forget-namespace!
  "Delete `namespace` behind the controller's back, as an outside actor would."
  [provider namespace]
  (swap! (:state provider) dissoc namespace))

(defn ^{:stratum 0} live-namespaces
  [provider]
  (set (keys @(:state provider))))

;------------------------------------------------------------------------------ Layer 1

(defrecord ^{:stratum 1} FakeProvider [state opts]
  protocol/WorkloadInput
  (exec-on-workload! [_ target command until]
    (if (and (some? (:fake/workload-uid opts)) (= (:fake/workload-uid opts) (:target/workload-uid target)))
      (private-input! state target command until opts)
      (world/missing target)))
  protocol/EnvironmentProvider
  (capabilities [_] (get opts :fake/capabilities world/default-capabilities))
  (probe [_ request]
    (when-let [probed (:fake/probe-fn opts)] (probed request))
    (get opts :fake/probe-failures []))
  (provision! [_ target _request]
    (let [walked (world/walk-steps (:fake/fail-step opts))
          fresh (str (random-uuid))
          [before _] (swap-vals! state world/provisioned (:target/namespace target) fresh (:target/generation target) (:applied walked))
          {:keys [applied failed]} (if (contains? before (:target/namespace target)) (world/walk-steps :step/namespace) walked)
          uid (when (seq applied) fresh)
          reported (if (:fake/uncertain-steps? opts) :outcome/uncertain :outcome/applied)]
      (when (and uid (:fake/recreated-after-provision? opts)) (swap! state world/recreated (:target/namespace target)))
      {:provision/uid (when-not (:fake/omit-uid? opts) uid)
       :provision/workload-uid (:fake/workload-uid opts)
       :provision/steps (cond-> (mapv #(world/step % reported) applied)
                          failed (conj (world/step failed :outcome/failed)))}))
  (observe [_ target]
    (let [space (get @state (:target/namespace target))]
      {:observed/uid (:uid space) :observed/generation (:generation space) :observed/ready? (boolean (:ready? space))}))
  (exec! [_ target command]
    (world/running! state target command (get opts :fake/exec-fn world/echo)))
  (write-file! [_ target path text]
    (let [[before _] (swap-vals! state world/with-file target path text)]
      (if (world/live before target) {:file/path path} (world/missing target))))
  (read-file [_ target path]
    (if-let [space (world/live @state target)]
      (get-in space [:files path] (world/file-missing path))
      (world/missing target)))
  (cancel! [_ target]
    (let [space (world/live @state target)]
      (when-not (:fake/no-steps? opts)
        {:cancel/steps [(world/step :step/workload-stopped (world/cancel-outcome space))]})))
  (deprovision! [_ target]
    (let [uncertain? (or (:fake/uncertain-deletes? opts) (:fake/no-steps? opts))
          [before _] (swap-vals! state world/delete target uncertain?)]
      (when-not (:fake/no-steps? opts)
        {:deprovision/steps [(world/step :step/namespace-deleted (world/delete-outcome before target uncertain?))]})))

  protocol/StagedProvision
  (start-provision! [this target request]
    (let [result (protocol/provision! this target request)] (delay result)))
  protocol/NamespaceKeyProvider
  (revoke-key! [_ target]
    (let [updated (swap! state world/revoked target)]
      (if (world/live updated target) :outcome/applied :outcome/uncertain)))

  protocol/ModelObservationProvider
  (observe-model-target [this target timeout-ms]
    (let [result (protocol/observe this target)]
      (if-let [interpose! (:fake/model-observe! opts)]
        (interpose! result timeout-ms)
        result)))

  protocol/ReadinessProvider
  (observe-state [_ target timeout-ms]
    (let [takes-ms (get opts :fake/observe-ms 0)]
      (try
        ((get opts :fake/wait! world/wait) (min takes-ms timeout-ms))
        (cond
          (> takes-ms timeout-ms) (refusal/reason-anomaly :anomalies.agent-environment/observe-timeout
                                                          {:timeout-ms timeout-ms})
          (world/live @state target) ((get opts :fake/observed-fn identity) (world/baseline-state target))
          :else (world/missing target))
        (catch InterruptedException _
          (world/interrupted :anomalies.agent-environment/observe-interrupted {})))))
  (run-check! [_ target check timeout-ms]
    (try
      (world/checking! state target (get opts :fake/observed-fn identity)
                       (get opts :fake/exec-fn (world/sleeping (get opts :fake/wait! world/wait))) check timeout-ms)
      (catch InterruptedException _
        (world/interrupted :anomalies.agent-environment/check-interrupted {:call/may-still-run? true})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create
  [opts]
  (->FakeProvider (atom {}) opts))
