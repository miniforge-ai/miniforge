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
(ns ai.miniforge.agent-environment.conformance.fixtures
  "Synthetic tenants, grants and requests the conformance checks run on.
   A world is one fresh controller with its own receipt log."
  (:require
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.ledger :as ledger]
   [ai.miniforge.agent-environment.lifecycle :as lifecycle]
   [ai.miniforge.agent-environment.schema :as schema]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface :as stores]
   [ai.miniforge.tenancy.interface :as tenancy])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} grant-ttl-seconds
  "Long enough that no check outlives its grant."
  3600)

(def ^{:stratum 0} template-hashes
  "Two distinct template hashes: the second makes a conflicting request."
  [(apply str (repeat 64 "a")) (apply str (repeat 64 "b"))])

(def ^{:stratum 0} policy-hash
  "A fixed policy hash: the checks vary templates, never policies."
  (apply str (repeat 64 "c")))

(def ^{:stratum 0} limits
  "Small enough for any provider's declared ceiling."
  {:limits/cpu-millicores 500 :limits/memory-mib 512 :limits/ephemeral-storage-mib 1024})

(def ^{:stratum 0} exec-timeout-ms
  "Generous for a no-op command in a freshly provisioned environment."
  30000)

(def ^{:stratum 0} probe-path
  "A path writable in any environment image."
  "/tmp/conformance-probe.txt")

(def ^{:stratum 0} probe-text
  "Content a write then read must return unchanged."
  "conformance probe")

(def ^{:stratum 0} short-budget-ms "The budget a bounded read or command check is given." 100)

(def ^{:stratum 0} slack-ms "How far past its budget a port or judge call the suite bounds may return." 1000)

(def ^{:stratum 0} declared-timeout-seconds "The timeout each declaration the suite judges carries." 60)

(def ^{:stratum 0} passing-check "A readiness check every environment image passes."
  {:check/name :conformance-true :check/kind :check/command :check/timeout-seconds 30 :check/argv ["true"]
   :check/expect-exit-code 0})

(def ^{:stratum 0} sleeping-check "A command check that runs until it is interrupted."
  {:check/name :conformance-sleep :check/kind :check/command :check/timeout-seconds 30 :check/argv ["sleep" "20"]
   :check/expect-exit-code 0})

(def ^{:stratum 0} start-poll-ms "How often the suite looks for a started check." 5)

(defn ^{:stratum 0} monotonic-ms "Milliseconds on the JVM's monotonic clock." [] (quot (System/nanoTime) 1000000))

(def ^{:stratum 0} interrupt-answer-ms "How long an interrupted check may take to return." 5000)

(def ^{:stratum 0} cleanup-budget-ms
  "How long a readiness check's cleanup may take, each release's deprovision and confirm-gone read
   included, before the suite fails the check: the port declares no cleanup budget."
  60000)

(def ^{:stratum 0} check-answer-ms
  "How long one readiness check may run, acquire and await included, before the suite fails it and
   interrupts it: far past every budget the check gives the port, so only a port that never answers
   reaches it."
  600000)

(def ^{:stratum 0} egress-check-answer-ms
  "Aggregate deadline for four serial acquisitions, readiness waits and network probes."
  (* 60 60 1000))

(def ^{:stratum 0} no-answer "A bounded call's value when the suite had to interrupt it." :conformance/no-answer)

(def ^{:stratum 0} absent-check "A readiness check on a Service no environment has."
  {:check/name :conformance-absent :check/kind :check/tcp :check/timeout-seconds 5
   :check/service "mf-conformance-absent" :check/port 80})

(defn ^{:stratum 0} acting-for [tenant-name now]
  (tenancy/establish-acting (tenancy/operator-identity tenant-name now) now))

(defn ^{:stratum 0} subtype? [reason result]
  (and (anomaly/anomaly? result) (= reason (anomaly/subtype result))))

(defn ^{:stratum 0} result [id passed? detail]
  {:check/id id
   :check/outcome (if passed? :check/passed :check/failed)
   :check/detail detail})

(defn ^{:stratum 0} memory-persister [lease path _text]
  {:artifact/path path :artifact/location (str (:lease/environment-uid lease) ":" path)})

(defn ^{:stratum 0} provision-grant
  "Issue a provision grant to `acting` for `w`'s run, under `constraints`
   (none by default), and record it in `w`'s grant authority, which the
   controller reads at each call."
  ([w acting] (provision-grant w acting {}))
  ([w acting constraints]
   (let [scope {:environment/tenant-id (:acting/tenant-id acting)
                :environment/run-id (:run-id w)}
         issued (grant/issue {:principal (str (:acting/principal-id acting))
                              :effect-class :effect/provision
                              :scope scope
                              :constraints constraints
                              :expires-at (:expires-at w)}
                             (:now w))]
     (swap! (:grants w) assoc (:grant/id issued) issued)
     issued)))

(defn ^{:stratum 0} outcomes
  "Receipt outcomes for `operations`, in emission order."
  [w & operations]
  (let [wanted (set operations)]
    (mapv :receipt/outcome (filter #(wanted (:receipt/operation %)) @(:receipts w)))))

(def ^{:stratum 0} already-gone
  "Release refusals meaning the check itself already released that lease."
  #{:anomalies.agent-environment/environment-released :anomalies.agent-environment/stale-lease})

(defn ^{:stratum 0} all-released?
  "True when `entries` is a ledger listing, not its anomaly, and every entry
   in it is released."
  [entries]
  (and (not (anomaly/anomaly? entries))
       (every? #(= :state/released (:entry/state %)) entries)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} declaring [& checks]
  {:declaration/contract readiness/contract-version :declaration/timeout-seconds declared-timeout-seconds
   :declaration/checks (vec checks)})

;; Plain try: this component has no slingshot dependency (rule 211).
(defn ^{:stratum 1} within
  "How `(f)` ended, run on a daemon thread for at most `ms` of wall-clock time: `:within/returned` on its
   own, with `:within/value`; `:within/threw`, the throwable as the value; or `:within/interrupted`, still
   running at `ms`. Its thread is then interrupted, and `:within/value` is what it returned within
   `interrupt-answer-ms` after, or `no-answer`: waiting lets its receipts land before the check's
   cleanup. An interrupt of the waiting caller interrupts the call too and is thrown on. A daemon
   thread, so a call that ignores the interrupt cannot keep the JVM alive."
  [ms f]
  (let [answer (promise)
        run (bound-fn [] (deliver answer (try [:within/returned (f)] (catch Throwable t [:within/threw t]))))
        running (doto (Thread. ^Runnable run "conformance-call") (.setDaemon true) .start)
        [ended value] (try (deref answer ms nil) (catch InterruptedException e (.interrupt running) (throw e)))]
    (if ended
      {:within/ended ended :within/value value}
      (do (.interrupt running)
          {:within/ended :within/interrupted
           :within/value (second (deref answer interrupt-answer-ms [nil no-answer]))}))))

(defn ^{:stratum 1} on-time
  "The value of a call `within` saw return on its own; what it threw, thrown again; `no-answer` for a call
   the suite had to interrupt, whatever it returned after: the port did not keep its budget."
  [{:within/keys [ended value]}]
  (case ended
    :within/returned value
    :within/threw (throw value)
    no-answer))

(def ^{:stratum 1} probe-command
  "A command every environment image can run and exit zero."
  {:exec/argv ["true"] :exec/timeout-ms exec-timeout-ms})

(defn ^{:stratum 1} world
  "A fresh controller over `provider`, two tenants, a receipt log, and a
   grant authority holding every grant `provision-grant` issues. The
   controller keeps leases in `ledger-store`, or an empty memory ledger."
  [provider isolation & [ledger-store]]
  (let [now (Instant/now)
        receipts (atom [])
        grants (atom {})
        store (or ledger-store (stores/memory-ledger))
        c (controller/create {:provider provider
                              :clock #(Instant/now)
                              :emit! #(swap! receipts conj %)
                              :persist! memory-persister
                              :ledger store
                              :current-grant #(get @grants %)})
        a (acting-for "conformance-tenant-a" now)
        b (acting-for "conformance-tenant-b" now)
        expires-at (.plusSeconds now grant-ttl-seconds)]
    {:c c
     :leases (atom [])
     :now now
     :expires-at expires-at
     :receipts receipts
     :grants grants
     :isolation isolation
     :run-id (random-uuid)
     :a a
     :b b}))

(defn ^{:stratum 1} request
  ([w acting] (request w acting (random-uuid) (first template-hashes)))
  ([w acting task-id template-hash]
   {:environment/contract-version schema/contract-version
    :environment/tenant-id (:acting/tenant-id acting)
    :environment/principal-id (:acting/principal-id acting)
    :environment/run-id (:run-id w)
    :environment/task-id task-id
    :environment/template-hash template-hash
    :environment/policy-hash policy-hash
    :environment/isolation (:isolation w)
    :environment/limits (get w :request-limits limits)
    :environment/expires-at (:expires-at w)}))

(defn ^{:stratum 1} acquire
  "Acquire and remember the lease, including the cleanup lease a failed
   provision returns, so `release-all!` can clean up."
  [w acting req]
  (let [env (lifecycle/acquire! (:c w) acting (provision-grant w acting) req)
        lease (or (:environment/lease env) (get-in env [:anomaly/data :environment/lease]))]
    (when lease (swap! (:leases w) conj [acting lease]))
    env))

(defn ^{:stratum 1} cleaned?
  "True when releasing `lease` confirmed it gone, or it was already gone. A
   release that throws is unconfirmed, and the other leases are still tried."
  [w [acting lease]]
  (let [released (try (lifecycle/release! (:c w) acting lease) (catch Exception _ nil))]
    (or (= :outcome/applied (:call/outcome released))
        (contains? already-gone (anomaly/subtype released)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} release-all!
  "Release every lease `w` acquired; true only when each is confirmed gone
   and the ledger shows no entry left anything but released, so a leak with
   no lease to retry still fails."
  [w]
  (let [released (mapv #(cleaned? w %) @(:leases w))
        entries (ledger/all-entries (:controller/ledger (:c w)))]
    (and (every? true? released)
         (all-released? entries))))
