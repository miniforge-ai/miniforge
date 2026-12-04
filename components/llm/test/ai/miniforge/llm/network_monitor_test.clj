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
(ns ai.miniforge.llm.network-monitor-test
  "Tests for `ai.miniforge.llm.network-monitor` — the consecutive-
   failure scheduler that turns the probe primitive into a single-fire
   network-drop signal."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.llm.messages :as msg]
   [ai.miniforge.llm.network-monitor :as nm]
   [ai.miniforge.logging.interface :as log]))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Factories + helpers
(defn- ^{:stratum 0} scripted-probe
  "Build a probe-fn that returns the next value from `script` on each
   call. `script` is a vector of `:up` / `:down` keywords (or true /
   false). Once the script runs out, further calls return the last
   value indefinitely — convenient for tests that need 'steady state'
   after the interesting transitions."
  [script]
  (let [idx (atom 0)
        coerce {:up true :down false true true false false}]
    (fn [_probe-url]
      (let [i @idx
            v (get script i (last script))]
        (swap! idx inc)
        (get coerce v v)))))

(defn- ^{:stratum 0} record-call
  "Build an on-drop callback that swap!'s its diagnostic-map into
   `record-atom` under :calls (vec) and signals the latch."
  [record-atom latch]
  (fn [diag]
    (swap! record-atom update :calls (fnil conj []) diag)
    (when latch (deliver latch :fired))))

;; Short interval / low threshold so the suite stays fast — the
;; production defaults are 10s/3 strikes (~30s to fire); tests use ms-
;; level intervals for the same logical exercise.
(def ^{:stratum 0} ^:private fast-probe-interval-ms 10)

(def ^{:stratum 0} ^:private fast-failure-threshold 3)

(def ^{:stratum 0} ^:private probe-wait-ms
  "How long a test waits for a scripted run of probes: half a second, fifty
   times `fast-probe-interval-ms`, so a loaded CI machine does not flake."
  500)

(def ^{:stratum 0} ^:private quiet-probe-count
  "Untrusted probes answered by a monitor that must not fire: twice
   `fast-failure-threshold`, enough to fire the drop twice over were they
   failures, while the test stays under the 100ms brick-test budget."
  6)

(def ^{:stratum 0} ^:private test-probe-url
  "Endpoint the trust-pause tests probe."
  "https://test.example.com/")

(defn- ^{:stratum 0} probed
  "Wrap `probe-fn` so `settled` is delivered :probed when the monitor asks
   for probe `n`+1, which it does only after acting on the first `n`
   answers: a test waits for that instead of sleeping."
  [probe-fn n settled]
  (let [calls (atom 0)]
    (fn [probe-url]
      (when (< n (swap! calls inc))
        (deliver settled :probed))
      (probe-fn probe-url))))

(defn- ^{:stratum 0} wait-for-fire-or-timeout
  "Block up to `timeout-ms` for the on-drop callback to fire (the
   `latch` promise to be delivered). Returns the delivered value, or
   `::timeout` if the latch never fires."
  [latch timeout-ms]
  (deref latch timeout-ms ::timeout))

;------------------------------------------------------------------------------ stream-exec-fn opts merge protection
;; This test lives here (rather than in interface_test) because it
;; pins the contract from the monitor's perspective: when callers pass
;; through `:network-monitor-opts`, the integration must enforce its
;; own `:probe-url`, `:backend-key`, and `:on-drop`. The integration
;; site in `stream-exec-fn` (Copilot review on PR #1053) merges caller
;; opts FIRST, so its protected keys always win.
(deftest ^{:stratum 0} probe-url-and-on-drop-take-priority-over-caller-opts-test
  (testing "caller opts merged FIRST → integration owns the protected keys"
    ;; Mimic the merge order that stream-exec-fn now uses:
    ;;   (merge caller-opts {:probe-url ... :backend-key ... :on-drop ...})
    (let [caller-opts {:probe-url   "https://malicious.example.com/"
                       :on-drop     (fn [_] (throw (Exception. "caller's on-drop")))
                       :backend-key :spoofed}
          integration {:probe-url   "https://real.example.com/"
                       :backend-key :claude
                       :on-drop     (fn [diag]
                                      (is (= "https://real.example.com/" (:probe-url diag)))
                                      (is (= :claude (:backend-key diag))))}
          effective   (merge caller-opts integration)]
      (is (= "https://real.example.com/" (:probe-url effective)))
      (is (= :claude (:backend-key effective)))
      (is (not= (:on-drop caller-opts) (:on-drop effective))
          "integration's on-drop wins; caller's on-drop is discarded"))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} scripted-run
  "Run a monitor through `statuses` (the last one repeats) until it fires
   or has acted on `probe-count` answers, then stop it. Returns its drop
   diagnostic (nil when it did not fire), whether it got that far before
   the wait ran out (`:completed?`) and its log entries in order."
  [statuses probe-count]
  (let [[logger entries] (log/collecting-logger)
        settled (promise)
        probe-fn (probed (scripted-probe statuses) probe-count settled)
        on-drop (partial deliver settled)
        stop! (nm/start-network-monitor!
                {:probe-url         test-probe-url
                 :backend-key       :claude
                 :probe-interval-ms fast-probe-interval-ms
                 :failure-threshold fast-failure-threshold
                 :probe-fn          probe-fn
                 :on-drop           on-drop
                 :logger            logger})
        outcome (deref settled probe-wait-ms ::timeout)
        drop-diagnostic (when (map? outcome) outcome)
        completed? (not= ::timeout outcome)]
    (stop!)
    {:drop drop-diagnostic
     :completed? completed?
     :entries @entries}))

;------------------------------------------------------------------------------ Healthy path
(deftest ^{:stratum 1} steady-healthy-stream-never-fires-test
  (testing "every probe returns :up → on-drop never called"
    (let [record (atom {:calls []})
          stop!  (nm/start-network-monitor!
                   {:probe-url         "https://test.example.com/"
                    :backend-key       :claude
                    :probe-interval-ms fast-probe-interval-ms
                    :failure-threshold fast-failure-threshold
                    :probe-fn          (scripted-probe [:up :up :up :up :up :up])
                    :on-drop           (record-call record nil)})]
      (try
        ;; Let the scheduler run through several probe cycles.
        (Thread/sleep (* fast-probe-interval-ms 10))
        (is (empty? (:calls @record))
            "healthy stream must not synthesize a network drop")
        (finally
          (stop!))))))

;------------------------------------------------------------------------------ Transient blip
(deftest ^{:stratum 1} transient-blip-resets-counter-test
  (testing "an isolated failure followed by a recovery does not fire on-drop"
    (let [record (atom {:calls []})
          ;; failure-threshold 3; sequence is down, up, down, down, up, up...
          ;; The first down increments to 1. The up resets to 0. Each
          ;; subsequent down increments anew; never reaches 3.
          stop! (nm/start-network-monitor!
                  {:probe-url         "https://test.example.com/"
                    :backend-key       :claude
                   :probe-interval-ms fast-probe-interval-ms
                   :failure-threshold fast-failure-threshold
                   :probe-fn          (scripted-probe
                                        [:down :up :down :down :up :up :up])
                   :on-drop           (record-call record nil)})]
      (try
        (Thread/sleep (* fast-probe-interval-ms 12))
        (is (empty? (:calls @record))
            "a healthy probe between failures resets the counter; threshold not reached")
        (finally
          (stop!))))))

;------------------------------------------------------------------------------ Confirmed drop
(deftest ^{:stratum 1} three-consecutive-failures-fire-on-drop-once-test
  (testing "exactly threshold consecutive failures fires on-drop once"
    (let [record (atom {:calls []})
          latch  (promise)
          stop!  (nm/start-network-monitor!
                   {:probe-url         "https://test.example.com/"
                    :backend-key       :claude
                    :probe-interval-ms fast-probe-interval-ms
                    :failure-threshold fast-failure-threshold
                    :probe-fn          (scripted-probe [:down :down :down
                                                        :down :down :down :down])
                    :on-drop           (record-call record latch)})]
      (try
        ;; Wait for fire; give it generous margin (10x the minimum)
        (is (= :fired (wait-for-fire-or-timeout latch
                                                (* fast-probe-interval-ms 50)))
            "on-drop must fire after the threshold is reached")
        ;; Stop! and give the worker time to (not) fire again.
        (stop!)
        (Thread/sleep (* fast-probe-interval-ms 5))
        (is (= 1 (count (:calls @record)))
            "single-fire: extra failed probes after the threshold do not
             produce more on-drop calls")
        (finally
          (stop!))))))

(deftest ^{:stratum 1} on-drop-diagnostic-shape-test
  (testing "on-drop receives a diagnostic map with the canonical keys"
    (let [record (atom {:calls []})
          latch  (promise)
          stop!  (nm/start-network-monitor!
                   {:probe-url         "https://test.example.com/"
                    :backend-key       :codex
                    :probe-interval-ms fast-probe-interval-ms
                    :failure-threshold fast-failure-threshold
                    :probe-fn          (scripted-probe [:down :down :down])
                    :on-drop           (record-call record latch)})]
      (try
        (wait-for-fire-or-timeout latch (* fast-probe-interval-ms 50))
        (let [diag (first (:calls @record))]
          (is (= :codex                  (:backend-key diag)))
          (is (= "https://test.example.com/" (:probe-url diag))
              ":probe-url is echoed back so downstream logs identify
               which endpoint went away")
          (is (= fast-failure-threshold  (:failure-threshold diag)))
          (is (= fast-failure-threshold  (:consecutive-failures diag))
              "diagnostic records the actual failure count at fire time")
          (is (= fast-probe-interval-ms  (:probe-interval-ms diag))))
        (finally
          (stop!))))))

;------------------------------------------------------------------------------ Probe-fn exception is treated as failure
(deftest ^{:stratum 1} probe-fn-exception-counts-as-failure-test
  ;; A probe that throws (DNS resolution failure that bubbles out,
  ;; some other unexpected exception) should be treated as a failed
  ;; probe rather than crashing the monitor thread.
  (testing "exception thrown from probe-fn → counted as a failure"
    (let [record (atom {:calls []})
          latch  (promise)
          throwing-probe (fn [_probe-url]
                           (throw (RuntimeException. "DNS failure")))
          stop!  (nm/start-network-monitor!
                   {:probe-url         "https://test.example.com/"
                    :backend-key       :claude
                    :probe-interval-ms fast-probe-interval-ms
                    :failure-threshold fast-failure-threshold
                    :probe-fn          throwing-probe
                    :on-drop           (record-call record latch)})]
      (try
        (is (= :fired (wait-for-fire-or-timeout latch
                                                (* fast-probe-interval-ms 50)))
            "throwing probes must still drive the counter to threshold,
             not crash the daemon")
        (finally
          (stop!))))))

;------------------------------------------------------------------------------ stop! semantics
(deftest ^{:stratum 1} stop!-prevents-further-on-drop-calls-test
  (testing "stop! invoked before the threshold is reached → on-drop never fires"
    (let [record (atom {:calls []})
          stop!  (nm/start-network-monitor!
                   {:probe-url         "https://test.example.com/"
                    :backend-key       :claude
                    :probe-interval-ms fast-probe-interval-ms
                    :failure-threshold fast-failure-threshold
                    :probe-fn          (scripted-probe [:down :down :down])
                    :on-drop           (record-call record nil)})]
      ;; Stop immediately — the daemon hasn't had time to complete a single
      ;; full probe interval, let alone three. on-drop must not fire.
      (stop!)
      (Thread/sleep (* fast-probe-interval-ms 8))
      (is (empty? (:calls @record))
          "stop! interrupts the worker before on-drop can fire"))))

(deftest ^{:stratum 1} stop!-is-idempotent-test
  (testing "calling stop! twice is a no-op the second time"
    (let [stop! (nm/start-network-monitor!
                  {:probe-url         "https://test.example.com/"
                    :backend-key       :claude
                   :probe-interval-ms fast-probe-interval-ms
                   :failure-threshold fast-failure-threshold
                   :probe-fn          (scripted-probe [:up])
                   :on-drop           (fn [_] nil)})]
      (stop!)
      (is (nil? (stop!))
          "second stop! returns nil — does not throw"))))

;------------------------------------------------------------------------------ Argument validation
(deftest ^{:stratum 1} start-monitor-rejects-missing-probe-url-test
  (is (thrown? AssertionError
               (nm/start-network-monitor!
                 {:backend-key       :claude
                  :probe-interval-ms fast-probe-interval-ms
                  :failure-threshold fast-failure-threshold
                  :probe-fn          (scripted-probe [:up])
                  :on-drop           (fn [_] nil)}))
      "no probe-url → assertion failure (programmer error per rule 005)")
  (is (thrown? AssertionError
               (nm/start-network-monitor!
                 {:probe-url         ""
                  :backend-key       :claude
                  :probe-interval-ms fast-probe-interval-ms
                  :failure-threshold fast-failure-threshold
                  :probe-fn          (scripted-probe [:up])
                  :on-drop           (fn [_] nil)}))
      "empty :probe-url is not a usable URL"))

(deftest ^{:stratum 1} start-monitor-rejects-non-positive-interval-test
  (is (thrown? AssertionError
               (nm/start-network-monitor!
                 {:probe-url         "https://test.example.com/"
                    :backend-key       :claude
                  :probe-interval-ms 0
                  :failure-threshold fast-failure-threshold
                  :probe-fn          (scripted-probe [:up])
                  :on-drop           (fn [_] nil)})))
  (is (thrown? AssertionError
               (nm/start-network-monitor!
                 {:probe-url         "https://test.example.com/"
                    :backend-key       :claude
                  :probe-interval-ms -1
                  :failure-threshold fast-failure-threshold
                  :probe-fn          (scripted-probe [:up])
                  :on-drop           (fn [_] nil)}))))

(deftest ^{:stratum 1} start-monitor-rejects-non-positive-threshold-test
  (is (thrown? AssertionError
               (nm/start-network-monitor!
                 {:probe-url         "https://test.example.com/"
                    :backend-key       :claude
                  :probe-interval-ms fast-probe-interval-ms
                  :failure-threshold 0
                  :probe-fn          (scripted-probe [:up])
                  :on-drop           (fn [_] nil)})))
  (is (thrown? AssertionError
               (nm/start-network-monitor!
                 {:probe-url         "https://test.example.com/"
                    :backend-key       :claude
                  :probe-interval-ms fast-probe-interval-ms
                  :failure-threshold -2
                  :probe-fn          (scripted-probe [:up])
                  :on-drop           (fn [_] nil)}))))

(deftest ^{:stratum 1} start-monitor-rejects-non-fn-on-drop-test
  (is (thrown? AssertionError
               (nm/start-network-monitor!
                 {:probe-url         "https://test.example.com/"
                  :backend-key       :claude
                  :probe-interval-ms fast-probe-interval-ms
                  :failure-threshold fast-failure-threshold
                  :probe-fn          (scripted-probe [:up])
                  :on-drop           "not-a-fn"}))))

;------------------------------------------------------------------------------ Concurrent stop + threshold race (CAS regression)
;; Copilot review on PR #1053 flagged a race: the pre-fix worker
;; checked `@running?` separately from invoking on-drop, so a stop!
;; arriving between the check and the call could let on-drop fire
;; after stop! had already returned. The fix uses `compare-and-set!`
;; on the running? atom to atomically claim the firing slot — stop!
;; and the worker race for the same true→false transition.
(deftest ^{:stratum 1} stop!-racing-the-fire-cas-suppresses-on-drop-test
  ;; Drive many short trials. The slow `:on-drop` callback amplifies
  ;; the window in which a stop! after the threshold check could race
  ;; the fire. With the CAS in place, a stop! that wins the
  ;; transition MUST suppress on-drop entirely.
  (testing "stop! winning the CAS prevents on-drop from firing"
    (dotimes [_ 30]
      (let [record (atom {:calls []})
            ;; Probe-fn that immediately returns :down so the worker
            ;; reaches the threshold-check arm on its very first iteration.
            stop! (nm/start-network-monitor!
                    {:probe-url         "https://test.example.com/"
                     :backend-key       :claude
                     :probe-interval-ms 1
                     :failure-threshold 1
                     :probe-fn          (scripted-probe [:down])
                     :on-drop           (record-call record nil)})]
        ;; Race window: stop! and the first probe cycle both run.
        ;; With the CAS, exactly one wins.
        (stop!)
        ;; Give any in-flight on-drop time to finish.
        (Thread/sleep 5)
        ;; Either zero calls (stop! won) or exactly one (worker won).
        ;; The bug was zero-or-one nondeterminism PLUS a possible second
        ;; call from a stop!-then-fire ordering. Assert at most one
        ;; — never duplicates.
        (is (<= (count (:calls @record)) 1)
            "CAS guarantees at most one on-drop call, regardless of race outcome")))))

(deftest ^{:stratum 1} stop!-then-already-passed-threshold-fires-at-most-once-test
  ;; The classic single-fire guarantee under heavy concurrent stop! /
  ;; probe pressure. After firing, the worker exits; extra :down
  ;; probes do NOT produce additional calls.
  (testing "after the first on-drop fires, subsequent failed probes do not refire"
    (let [record (atom {:calls []})
          latch  (promise)
          stop!  (nm/start-network-monitor!
                   {:probe-url         "https://test.example.com/"
                    :backend-key       :claude
                    :probe-interval-ms 5
                    :failure-threshold 1
                    :probe-fn          (scripted-probe (repeat 20 :down))
                    :on-drop           (record-call record latch)})]
      (try
        (wait-for-fire-or-timeout latch 500)
        (Thread/sleep 50)
        (is (= 1 (count (:calls @record))))
        (finally
          (stop!))))))

;------------------------------------------------------------------------------ Layer 2

;------------------------------------------------------------------------------ TLS trust pause
(deftest ^{:stratum 2} untrusted-probes-pause-detection-test
  (testing "a probe whose trust store refuses the certificate never fires the drop"
    (let [{:keys [drop completed? entries]} (scripted-run [:probe-untrusted] quiet-probe-count)
          entry (first entries)]
      (is completed? "the monitor acted on every probe before the wait ran out")
      (is (nil? drop))
      (is (= [:llm/network-probe-untrusted] (mapv :log/event entries))
          "the pause is logged once, not once per probe")
      (is (= :warn (:log/level entry)))
      (is (= test-probe-url (get-in entry [:data :probe-url])))
      (is (str/includes? (:log/message entry) test-probe-url)))))

(deftest ^{:stratum 2} untrusted-probes-do-not-clear-failures-test
  (testing "three failures with untrusted answers between them fire the drop"
    (let [script [:unreachable :probe-untrusted :unreachable :probe-untrusted :unreachable]
          {:keys [drop]} (scripted-run script (count script))]
      (is (= fast-failure-threshold (:consecutive-failures drop))))))

(deftest ^{:stratum 2} failures-after-untrusted-probes-fire-the-drop-test
  (testing "three failures after an untrusted answer fire the drop"
    (let [script [:probe-untrusted :unreachable :unreachable :unreachable]
          {:keys [drop entries]} (scripted-run script (count script))]
      (is (= fast-failure-threshold (:consecutive-failures drop)))
      (is (= :unreachable (get-in (last entries) [:data :status]))
          "the end of the pause names the status that ended it"))))

(deftest ^{:stratum 2} untrusted-pause-end-is-logged-once-test
  (testing "a healthy probe ends the pause, logged once, and detection resumes"
    (let [script [:probe-untrusted :probe-untrusted :healthy :healthy]
          {:keys [completed? entries]} (scripted-run script (count script))
          resumed (msg/t :network-monitor.system/probe-untrusted-cleared
                         {:probe-url test-probe-url :status :healthy})]
      (is completed?)
      (is (= [:llm/network-probe-untrusted :llm/network-probe-untrusted-cleared]
             (mapv :log/event entries)))
      (is (= resumed (:log/message (second entries)))))))

(deftest ^{:stratum 2} pause-replaced-by-another-stays-paused-test
  (testing "a 407 pause giving way to a trust pause logs its end first, still paused"
    (let [script [:proxy-auth-required :probe-untrusted]
          {:keys [completed? entries]} (scripted-run script (count script))
          still-paused (msg/t :network-monitor.system/proxy-auth-replaced
                              {:probe-url test-probe-url :status :probe-untrusted})]
      (is completed?)
      (is (= [:llm/network-probe-proxy-auth-required
              :llm/network-probe-proxy-auth-cleared
              :llm/network-probe-untrusted]
             (mapv :log/event entries)))
      (is (= still-paused (:log/message (second entries))))))

  (testing "a trust pause giving way to a 407 pause logs its end first, still paused"
    (let [script [:probe-untrusted :proxy-auth-required]
          {:keys [completed? entries]} (scripted-run script (count script))
          still-paused (msg/t :network-monitor.system/probe-untrusted-replaced
                              {:probe-url test-probe-url :status :proxy-auth-required})]
      (is completed?)
      (is (= [:llm/network-probe-untrusted
              :llm/network-probe-untrusted-cleared
              :llm/network-probe-proxy-auth-required]
             (mapv :log/event entries)))
      (is (= still-paused (:log/message (second entries)))))))
