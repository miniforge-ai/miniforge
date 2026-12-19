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
(ns ai.miniforge.agent-environment.conformance
  "The contract suite every provider must pass. Each check drives a fresh
   controller through the public lifecycle with synthetic tenants and
   grants. A check with no fixture from the provider is unrun, never passed."
  (:require
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [ai.miniforge.agent-environment.conformance.egress :as egress]
   [ai.miniforge.agent-environment.conformance.egress.acquisitions :as acquisitions]
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.lifecycle :as lifecycle]
   [ai.miniforge.agent-environment.schema :as schema]
   [ai.miniforge.anomaly.interface :as anomaly]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} duplicate-acquire [w]
  (let [req (fx/request w (:a w))
        first-env (fx/acquire w (:a w) req)
        second-env (fx/acquire w (:a w) req)]
    (fx/result :check/duplicate-acquire-returns-one-environment
               (and (map? first-env) (= first-env second-env)
                    (= [:outcome/applied :outcome/duplicate] (fx/outcomes w :environment/acquire)))
               {:acquire (fx/outcomes w :environment/acquire)})))

(defn- ^{:stratum 0} conflicting-request [w]
  (let [req (fx/request w (:a w))
        env (fx/acquire w (:a w) req)
        changed (assoc req :environment/template-hash (second fx/template-hashes))
        refused (fx/acquire w (:a w) changed)
        intact (lifecycle/readiness (:c w) (:a w) (:environment/lease env))]
    (fx/result :check/conflicting-request-refused
               (and (fx/subtype? :anomalies.agent-environment/conflicting-request refused)
                    (map? intact)
                    (not (anomaly/anomaly? intact)))
               {:refused (anomaly/subtype refused)})))

(defn- ^{:stratum 0} forged-tenant [w]
  (let [forged (fx/acquire w (:a w) (fx/request w (:b w)))
        env (fx/acquire w (:b w) (fx/request w (:b w)))
        borrowed (lifecycle/exec! (:c w) (:a w) (:environment/lease env) fx/probe-command)]
    (fx/result :check/forged-tenant-refused
               (and (fx/subtype? :anomalies.agent-environment/forged-tenant forged)
                    (some? (:environment/lease env))
                    (fx/subtype? :anomalies.agent-environment/forged-tenant borrowed))
               {:acquire (anomaly/subtype forged) :exec (anomaly/subtype borrowed)})))

(defn- ^{:stratum 0} grant-required [w]
  (let [req (fx/request w (:a w))
        absent (lifecycle/acquire! (:c w) (:a w) nil req)
        other-run (fx/provision-grant (assoc w :run-id (random-uuid)) (:a w))
        mismatched (lifecycle/acquire! (:c w) (:a w) other-run req)]
    (fx/result :check/grant-required
               (and (fx/subtype? :anomalies.agent-environment/grant-absent absent)
                    (fx/subtype? :anomalies.agent-environment/grant-scope-mismatch mismatched))
               {:absent (anomaly/subtype absent) :other-run (anomaly/subtype mismatched)})))

(defn- ^{:stratum 0} stale-lease [w await-ready]
  (let [req (fx/request w (:a w))
        old-env (fx/acquire w (:a w) req)
        _ (lifecycle/release! (:c w) (:a w) (:environment/lease old-env))
        new-env (fx/acquire w (:a w) req)
        _ (await-ready #(lifecycle/readiness (:c w) (:a w) (:environment/lease new-env)))
        stale (lifecycle/exec! (:c w) (:a w) (:environment/lease old-env) fx/probe-command)
        current (lifecycle/exec! (:c w) (:a w) (:environment/lease new-env) fx/probe-command)]
    (fx/result :check/stale-lease-refused
               (and (fx/subtype? :anomalies.agent-environment/stale-lease stale)
                    (not (anomaly/anomaly? current))
                    (< (get-in old-env [:environment/lease :lease/generation])
                       (get-in new-env [:environment/lease :lease/generation])))
               {:stale (anomaly/subtype stale)})))

(defn- ^{:stratum 0} lifecycle-roundtrip [w await-ready]
  (let [c (:c w)
        a (:a w)
        lease (:environment/lease (fx/acquire w a (fx/request w a)))
        ready (await-ready #(lifecycle/readiness c a lease))
        ran (lifecycle/exec! c a lease fx/probe-command)
        written (lifecycle/write-file! c a lease fx/probe-path fx/probe-text)
        read-back (lifecycle/read-file c a lease fx/probe-path)
        artifacts (lifecycle/persist-artifacts! c a lease [fx/probe-path])
        cancelled (lifecycle/cancel! c a lease)
        after-cancel (lifecycle/exec! c a lease fx/probe-command)
        released (lifecycle/release! c a lease)
        after-release (lifecycle/readiness c a lease)]
    (fx/result :check/lifecycle-roundtrip
               (and (:readiness/ready? ready)
                    (= 0 (:exec/exit ran))
                    (every? #(string? (get ran %)) [:exec/stdout :exec/stderr])
                    (map? written)
                    (not (anomaly/anomaly? written))
                    (= fx/probe-text read-back)
                    (vector? artifacts)
                    (= 1 (count artifacts))
                    (= :outcome/applied (:call/outcome cancelled))
                    (fx/subtype? :anomalies.agent-environment/environment-cancelled after-cancel)
                    (= :outcome/applied (:call/outcome released))
                    (fx/subtype? :anomalies.agent-environment/environment-released after-release))
               {:ready ready :exec (:exec/exit ran) :release released})))

(defn- ^{:stratum 0} partial-provisioning [w]
  (let [refused (fx/acquire w (:a w) (fx/request w (:a w)))]
    (fx/result :check/partial-provisioning-receipts
               (and (fx/subtype? :anomalies.agent-environment/provisioning-failed refused)
                    (= [:outcome/partial] (fx/outcomes w :environment/acquire))
                    (= 1 (count (fx/outcomes w :environment/release))))
               {:acquire (fx/outcomes w :environment/acquire) :release (fx/outcomes w :environment/release)})))

(defn- ^{:stratum 0} target-of
  "The port target naming acquired environment `env`."
  [env]
  {:target/namespace (:environment/namespace env) :target/uid (:environment/uid env)
   :target/generation (get-in env [:environment/lease :lease/generation])})

(defn- ^{:stratum 0} bounded
  "`(call)`'s value when it returned on its own within `budget-ms` and the slack; else as `fx/on-time`: a
   call the suite had to interrupt is `fx/no-answer`, since the port did not keep the budget it was given."
  [budget-ms call]
  (fx/on-time (fx/within (+ budget-ms fx/slack-ms) call)))

(defn- ^{:stratum 0} runs-in
  "How many checks `checks-run` says `p` has run in `env`'s namespace; 0 without it."
  [checks-run p env]
  (count (when checks-run (checks-run p (:environment/namespace env)))))

(defn- ^{:stratum 0} receipts-unqualified [worlds]
  (let [all (mapcat (comp deref :receipts) worlds)
        bad (remove #(and (m/validate schema/Receipt %) (= :profile/unqualified (:receipt/profile %))) all)]
    (fx/result :check/receipts-valid-and-unqualified (and (seq all) (empty? bad)) {:invalid (count bad)})))

(defn- ^{:stratum 0} cleanup-confirmed [cleaned]
  (fx/result :check/cleanup-confirmed (every? true? cleaned) {:unconfirmed (count (remove true? cleaned))}))

(defn- ^{:stratum 0} unrun [id]
  {:check/id id :check/outcome :check/unrun :check/detail {}})

(def ^{:stratum 0} default-isolation
  "Isolation the suite requests unless the provider's fixture says otherwise."
  :isolation/shared-kernel)

(defn- ^{:stratum 0} call-once [f] (f))

(defn- ^{:stratum 0} answered-in
  "`check` run `fx/within` `ms`: failed as `id` when it has not answered by then, its thread interrupted."
  [id ms check]
  (fn [w]
    (let [result (fx/on-time (fx/within ms #(check w)))]
      (if (= fx/no-answer result) (fx/result id false {:no-answer-ms ms}) result))))

(defn- ^{:stratum 0} checked
  "Run check `id` on `w`, then release everything it acquired with `clean!`,
   `fx/release-all!` unless given; returns the result and whether cleanup
   was confirmed. A check that throws, such as a readiness hook timing out,
   is that check failed, and the rest still run."
  [[id check w] & [clean!]]
  (let [cleaned (volatile! false)
        result (try (check w)
                    (catch Exception e (fx/result id false {:thrown (.getName (class e))}))
                    (finally (vreset! cleaned ((or clean! fx/release-all!) w))))]
    [result @cleaned]))

(defn- ^{:stratum 0} released-in-time
  "`fx/release-all!` for `w`, or `fx/no-answer` when it has not returned within `fx/cleanup-budget-ms` and
   the slack: a deprovision or confirm-gone read that never returns is interrupted, and the suite moves on."
  [w]
  (fx/on-time (fx/within (+ fx/cleanup-budget-ms fx/slack-ms) #(fx/release-all! w))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} checked-in-time
  "`checked` with its cleanup bounded by `released-in-time`. A cleanup that did not answer is unconfirmed
   and fails the check, its detail naming the bound as `:cleanup/no-answer-ms`."
  [run]
  (let [[result cleaned] (checked run released-in-time)]
    (if (= fx/no-answer cleaned)
      [(-> result
           (assoc :check/outcome :check/failed)
           (assoc-in [:check/detail :cleanup/no-answer-ms] (+ fx/cleanup-budget-ms fx/slack-ms)))
       false]
      [result cleaned])))

(defn- ^{:stratum 1} judged
  "A ready environment is judged ready, and not ready by a check on a Service it lacks. Each judge call
   must return on its own within the declaration's timeout and the slack."
  [{:keys [c a] :as w} await-ready]
  (let [lease (:environment/lease (fx/acquire w a (fx/request w a)))
        _ (await-ready #(lifecycle/readiness c a lease))
        judging (fn [controller & checks]
                  (let [declaration (apply fx/declaring checks)]
                    (bounded (* 1000 (:declaration/timeout-seconds declaration))
                             #(lifecycle/judge! controller a lease declaration 0))))
        ready (judging c fx/passing-check)
        absent (judging (assoc-in c [:controller/judge :judge/max-attempts] 1) fx/passing-check fx/absent-check)]
    (fx/result :check/judge-reads-state-and-runs-checks
               (and (true? (:readiness/ready? ready)) (= :reason/check-failed (:readiness/reason absent))
                    (= [:outcome/applied :outcome/applied] (fx/outcomes w :environment/judge)))
               {:ready ready :absent absent})))

(defn- ^{:stratum 1} observe-bounded
  "A read of the acquired environment given a short budget returns on its
   own within it, give or take the slack, on `clock-ms`: a state or an
   anomaly. A read the suite had to interrupt at the budget and slack of
   wall-clock time fails, whatever it returned after, and so does a failed
   acquire, which proves nothing."
  [w clock-ms]
  (let [env (fx/acquire w (:a w) (fx/request w (:a w)))
        started (clock-ms)
        answer (bounded fx/short-budget-ms #(protocol/observe-state (get-in w [:c :controller/provider]) (target-of env)
                                                                    fx/short-budget-ms))
        ms (- (clock-ms) started)]
    (fx/result :check/readiness-observe-bounded
               (and (some? (:environment/uid env))
                    (<= ms (+ fx/short-budget-ms fx/slack-ms))
                    (or (anomaly/anomaly? answer) (m/validate readiness/ObservedState answer)))
               {:ms ms :answer answer})))

(defn- ^{:stratum 1} check-bounded
  "A command check that outlasts a short budget is stopped at it: the port
   returns on its own, within the budget and slack on `clock-ms`, the
   check's timed-out result. A call the suite had to interrupt fails,
   whatever it returned after, and so does a failed acquire."
  [w clock-ms]
  (let [env (fx/acquire w (:a w) (fx/request w (:a w)))
        started (clock-ms)
        answer (bounded fx/short-budget-ms #(protocol/run-check! (get-in w [:c :controller/provider]) (target-of env)
                                                                 fx/sleeping-check fx/short-budget-ms))
        ms (- (clock-ms) started)]
    (fx/result :check/readiness-check-bounded
               (and (some? (:environment/uid env))
                    (<= ms (+ fx/short-budget-ms fx/slack-ms))
                    (= {:result/check (:check/name fx/sleeping-check) :result/timed-out? true} answer))
               {:ms ms :answer answer})))

(defn- ^{:stratum 1} readiness-port-fenced
  "Both port operations refuse a target with another UID, or one missing
   its UID or namespace or holding them as the wrong types, and run nothing
   in the environment's namespace, as `(checks-run provider namespace)`
   counts; an answer marked as one that may still run is no refusal. Then
   the environment's own target reads as a state and its check exits 0 and
   is counted, so a failed acquire, a port that refuses every target, or a
   missing or blind `checks-run` fails the check. Each call must return on
   its own within its budget and the slack."
  [w checks-run]
  (let [env (fx/acquire w (:a w) (fx/request w (:a w)))
        own (target-of env)
        wrong [(assoc own :target/uid "conformance-other-uid") (dissoc own :target/uid) (dissoc own :target/namespace)
               (-> own (update :target/namespace keyword) (update :target/uid keyword))]
        p (get-in w [:c :controller/provider])
        ran #(runs-in checks-run p env)
        before (ran)
        read #(bounded fx/exec-timeout-ms (fn [] (protocol/observe-state p % fx/exec-timeout-ms)))
        check #(bounded fx/exec-timeout-ms (fn [] (protocol/run-check! p % fx/passing-check fx/exec-timeout-ms)))
        answers (into [] (mapcat (juxt read check)) wrong)
        after-wrong (ran)
        state (read own)
        checked-own (check own)
        after-own (ran)]
    (fx/result :check/readiness-port-refuses-another-uid
               (and (every? #(and (anomaly/anomaly? %) (not (get-in % [:anomaly/data :call/may-still-run?]))) answers)
                    (= before after-wrong)
                    (m/validate readiness/ObservedState state)
                    (= {:result/check (:check/name fx/passing-check) :result/exit-code 0} checked-own)
                    (= (inc after-wrong) after-own))
               {:answers answers :runs [before after-wrong after-own] :state state :checked-own checked-own})))

(defn- ^{:stratum 1} interrupt-unseen
  "A check interrupted while it runs returns within the slack, as the port
   promises: a `check-interrupted` anomaly marked as an end that was not
   seen, with the thread's interrupt flag set. A report that it stopped, a
   throw, a cleared flag or no answer fails. The interrupt comes once
   `checks-run` shows the check started, or once the budget the check is
   given has passed, so a port may take its time to start it; it proves
   something only when the environment was acquired with its UID, the
   count went up and no answer had come before it, so the check fails
   without any of those."
  [w checks-run]
  (let [env (fx/acquire w (:a w) (fx/request w (:a w)))
        own (target-of env)
        p (get-in w [:c :controller/provider])
        budget fx/exec-timeout-ms
        before (runs-in checks-run p env)
        answer (promise)
        running (doto (Thread. #(deliver answer (try [(protocol/run-check! p own fx/sleeping-check budget)
                                                      (.isInterrupted (Thread/currentThread))]
                                                     (catch Throwable e [(str e) false]))))
                  (.setDaemon true))]
    (.start running)
    (loop [polls (quot budget fx/start-poll-ms)]
      (when (and (pos? polls) (= before (runs-in checks-run p env)) (not (realized? answer)))
        (deref answer fx/start-poll-ms nil)
        (recur (dec polls))))
    (let [in-flight {:acquired? (some? (:environment/uid env)) :running? (< before (runs-in checks-run p env))
                     :unanswered? (not (realized? answer))}
          _ (.interrupt running)
          [result flag] (deref answer fx/interrupt-answer-ms [:no-answer false])]
      (fx/result :check/readiness-interrupt-unseen
                 (and (every? true? (vals in-flight))
                      (= :anomalies.agent-environment/check-interrupted (anomaly/subtype result))
                      (true? (get-in result [:anomaly/data :call/may-still-run?]))
                      (true? flag))
                 {:result result :interrupted? flag :before-interrupt in-flight}))))

(defn ^{:stratum 1} run
  [{:keys [make-provider make-partial-provider] :as opts}]
  (let [isolation (get opts :isolation default-isolation)
        await-ready (get opts :await-ready call-once)
        fresh #(fx/world (make-provider) isolation)
        partial-world (when make-partial-provider (fx/world (make-partial-provider) isolation))
        runs [[:check/duplicate-acquire-returns-one-environment duplicate-acquire (fresh)]
              [:check/conflicting-request-refused conflicting-request (fresh)]
              [:check/forged-tenant-refused forged-tenant (fresh)]
              [:check/grant-required grant-required (fresh)]
              [:check/stale-lease-refused #(stale-lease % await-ready) (fresh)]
              [:check/lifecycle-roundtrip #(lifecycle-roundtrip % await-ready) (fresh)]]
        outcomes (cond-> (mapv checked runs)
                   partial-world (conj (checked [:check/partial-provisioning-receipts partial-provisioning partial-world])))
        worlds (cond-> (mapv last runs) partial-world (conj partial-world))]
    (-> (mapv first outcomes)
        (cond-> (nil? partial-world) (conj (unrun :check/partial-provisioning-receipts)))
        (conj (receipts-unqualified worlds))
        (conj (cleanup-confirmed (mapv second outcomes))))))

(defn ^{:stratum 1} run-egress
  "The egress check, apart from `run`: it says what a cluster's network
   does, not what a provider does. See `interface/run-egress-conformance`.
   Its cleanup has no bound of its own, as in `run`: it deletes four
   environments, and one it gave up on would stay."
  [{:keys [make-provider allowed refused] :as opts}]
  (if (and (seq allowed) (seq refused))
    (let [answer-ms (get opts :egress-check-answer-ms fx/egress-check-answer-ms)
          world (fx/world (make-provider) (get opts :isolation default-isolation))
          grant-ms (max (* 1000 fx/grant-ttl-seconds) (+ answer-ms fx/interrupt-answer-ms))
          expires (.plusMillis ^java.time.Instant (:now world) grant-ms)
          w (assoc world :acquisition-state (acquisitions/state) :expires-at expires
                   :hosted-worker? (:hosted-worker? opts))
          check #(egress/confined % (merge {:await-ready call-once} opts))
          [result cleaned] (checked [:check/egress-confined (answered-in :check/egress-confined answer-ms check) w]
                                    acquisitions/close!)]
      [result (receipts-unqualified [w]) (cleanup-confirmed [cleaned])])
    [(unrun :check/egress-confined)]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-readiness
  "The readiness port's suite, apart from `run` until every provider has the port; `run`'s options and shape,
   plus `:checks-run`, `(checks-run provider namespace)`: the checks the provider has run in `namespace`,
   and `:clock-ms`, the clock a bounded read or check is timed on, the JVM's monotonic clock unless given.
   Each port and judge call must return on its own within its budget and `fx/slack-ms`; one the suite
   had to interrupt fails its check. Each check that has not answered after `fx/check-answer-ms` fails,
   and so does each whose cleanup has not answered after `fx/cleanup-budget-ms` and the slack, so a port
   that never returns fails the suite instead of holding it."
  [{:keys [make-provider checks-run] :as opts}]
  (let [fresh #(fx/world (make-provider) (get opts :isolation default-isolation))
        runs [[:check/judge-reads-state-and-runs-checks #(judged % (get opts :await-ready call-once)) (fresh)]
              [:check/readiness-port-refuses-another-uid #(readiness-port-fenced % checks-run) (fresh)]
              [:check/readiness-observe-bounded #(observe-bounded % (get opts :clock-ms fx/monotonic-ms)) (fresh)]
              [:check/readiness-check-bounded #(check-bounded % (get opts :clock-ms fx/monotonic-ms)) (fresh)]
              [:check/readiness-interrupt-unseen #(interrupt-unseen % checks-run) (fresh)]]
        outcomes (mapv (fn [[id check w]] (checked-in-time [id (answered-in id fx/check-answer-ms check) w])) runs)]
    (conj (mapv first outcomes) (receipts-unqualified (mapv last runs)) (cleanup-confirmed (mapv second outcomes)))))
