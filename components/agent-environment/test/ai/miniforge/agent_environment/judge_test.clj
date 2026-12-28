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
(ns ai.miniforge.agent-environment.judge-test
  (:require
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.fake :as fake]
   [ai.miniforge.agent-environment.fake.world :as world]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.ledger-faults :as faults]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.latency.interface :as latency]
   [ai.miniforge.execution-grant.interface :as grant]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]
   [malli.error :as me])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} declaration
  "A declaration of command checks named `check-names`, each allowed longer than any judge call here."
  [timeout-seconds & check-names]
  {:declaration/contract readiness/contract-version :declaration/timeout-seconds timeout-seconds
   :declaration/checks (mapv #(hash-map :check/name % :check/kind :check/command :check/timeout-seconds 3600
                                        :check/argv ["bin/check" (name %)] :check/expect-exit-code 0)
                             check-names)})

(defn- ^{:stratum 0} outcome [v] ((juxt :readiness/ready? :readiness/reason :readiness/exit-code) v))

(defn- ^{:stratum 0} slow-exec
  "An exec function that keeps each command's timeout in `seen` and moves `time` on 20 seconds."
  [seen time]
  (fn [command]
    (swap! seen conj (:exec/timeout-ms command))
    (swap! time #(.plusSeconds ^Instant % 20))
    {:exec/exit 0 :exec/stdout "" :exec/stderr ""}))

(defn- ^{:stratum 0} faked [opts] (fn [_time] (env/fake-provider opts)))

(defn- ^{:stratum 0} exit-0 [_command] {:exec/exit 0 :exec/stdout "" :exec/stderr ""})

(defn- ^{:stratum 0} unready-for
  "A fake whose environments read an api Deployment unready for `seconds` on the clock `time`, counting each
   read the fake makes, for its state or a check, in `reads` when given."
  [seconds & [reads]]
  (fn [time]
    (let [ready-at (.plusSeconds ^Instant @time seconds)
          api {:workload/name "api" :workload/kind "deployment" :workload/desired 1 :workload/ready 0 :workload/pods []}
          unready #(do (some-> reads (swap! inc))
                       (cond-> % (.isBefore ^Instant @time ready-at) (assoc :observed/workloads [api])))]
      (env/fake-provider {:fake/observed-fn unready}))))

(defn- ^{:stratum 0} paced
  "A fake on the clock `time` whose reads take 100 ms and commands 300 ms, with an api Deployment unready for 8 s."
  [time]
  (let [ready-at (.plusSeconds ^Instant @time 8)
        api {:workload/name "api" :workload/kind "deployment" :workload/desired 1 :workload/ready 0 :workload/pods []}
        tick! (fn [ms] (swap! time #(.plusMillis ^Instant % ms)))]
    (env/fake-provider {:fake/observed-fn #(do (tick! 100) (cond-> % (.isBefore ^Instant @time ready-at)
                                                                   (assoc :observed/workloads [api])))
                        :fake/exec-fn (fn [_] (tick! 300) {:exec/exit 0 :exec/stdout "" :exec/stderr ""})})))

(defn- ^{:stratum 0} kept
  "A `:spans!` port that keeps each batch in `batches`."
  [batches]
  (fn [batch] (swap! batches conj batch) nil))

(defn- ^{:stratum 0} leased-world
  "An environment on `(make-provider time)`, judged on the clock `time` with `options`; pauses go to `:slept`.
   Its leases are kept in `(:ledger options)`, or a memory ledger."
  [make-provider options]
  (let [time (atom (Instant/now))
        slept (atom [])
        pause (fn [ms] (swap! slept conj ms) (swap! time #(.plusMillis ^Instant % ms)) true)
        w (fx/world (make-provider time) :isolation/shared-kernel (:ledger options))
        c (faults/controller-over w (get-in w [:c :controller/ledger])
                                  (merge {:clock #(deref time) :sleep! pause} (dissoc options :ledger)))
        timed (assoc w :c c :slept slept)]
    (assoc timed :lease (:environment/lease (fx/acquire timed (:a timed) (fx/request timed (:a timed)))))))

(def ^{:stratum 0} ledger-kinds
  "Each kind of ledger store a call settles through, made fresh."
  (let [dir #(str (.toFile (Files/createTempDirectory "judge-ledger" (into-array FileAttribute []))))]
    [[:memory (constantly nil)] [:file #(env/file-ledger (dir))] [:journal #(env/journal-ledger (dir))]]))

(defn- ^{:stratum 0} judge [w decl & [exit-code]] (env/judge! (:c w) (:a w) (:lease w) decl exit-code))

(defn- ^{:stratum 0} entry [w] (controller/entry (:c w) (lease/lease-key (:lease w))))

(defn- ^{:stratum 0} namespace-of
  [w]
  (:target/namespace (controller/target (controller/entry (:c w) (lease/lease-key (:lease w))))))

(defn- ^{:stratum 0} once-then
  "A function that calls `first-call` on its first call and `later` after."
  [first-call later]
  (let [first? (atom true)]
    (fn [& args] (apply (if (compare-and-set! first? true false) first-call later) args))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} one-check (declaration 60 :a))

(defn- ^{:stratum 1} in-flight [w] (map :admission/operation (vals (:entry/admissions (entry w)))))

(deftest ^{:stratum 1} test-checks-share-the-deadline-and-one-not-started-by-it-has-no-result
  (let [seen (atom [])
        w (leased-world #(env/fake-provider {:fake/exec-fn (slow-exec seen %)}) {})]
    (is (= [false :reason/readiness-timeout 86] (outcome (judge w (declaration 30 :a :b :c)))))
    (is (= [30000 10000] @seen)))
  (testing "given a declaration longer than the controller's cap → the cap bounds the checks"
    (let [seen (atom [])
          w (leased-world #(env/fake-provider {:fake/exec-fn (slow-exec seen %)})
                          {:judge {:judge/max-timeout-seconds 25}})]
      (judge w (declaration 900 :a :b))
      (is (= [25000 5000] @seen)))))

(defn- ^{:stratum 1} checks-run [w] (map :check/name (fake/checks (:controller/provider (:c w)) (namespace-of w))))

(defn- ^{:stratum 1} unseen-marks
  "Whether each admission in flight on `w`'s entry, read from its ledger, has its end marked unseen."
  [w]
  (map :admission/end-unseen? (vals (:entry/admissions (entry w)))))

(deftest ^{:stratum 1} test-an-interrupted-judge-sends-its-spans-after-the-receipt-with-the-flag-clear
  (let [waiting (promise)
        answer (promise)
        emitted (atom [])
        flag #(.isInterrupted (Thread/currentThread))
        w (leased-world (faked {:fake/observe-ms 60000
                                :fake/wait! (fn [ms] (deliver waiting true) (Thread/sleep (long ms)))})
                        {:emit! (fn [_receipt] (swap! emitted conj [:receipt (flag)]))
                         :spans! #(do (swap! emitted conj [(mapv (fn [e] (get e :span/name :summary)) %) (flag)]) nil)})
        judging (Thread. #(deliver answer [(judge w (declaration 120 :a)) (.isInterrupted (Thread/currentThread))]))]
    (.start judging)
    (deref waiting 10000 nil)
    (.interrupt judging)
    (is (= [:anomalies.agent-environment/observe-interrupted true]
           (update (deref answer 10000 [nil false]) 0 anomaly/subtype)))
    (is (= [[:receipt false] [[:judge/observe :judge/snapshot :judge/call :summary] false]]
           (take-last 2 @emitted)))))

(deftest ^{:stratum 1} test-a-provider-call-that-throws-still-sends-the-spans-after-the-receipt
  (let [at-second-check (fn [thrown] (let [n (atom 0)]
                                       (fn [command] (if (= 2 (swap! n inc)) (throw thrown) (exit-0 command)))))
        thrown-on (fn [_reason _data] (throw (InterruptedException.)))
        flag #(.isInterrupted (Thread/currentThread))
        checked [[:judge/observe nil nil] [:judge/check nil :a] [:judge/check :threw :b] [:judge/snapshot :threw nil]
                 [:judge/call :threw nil]]]
    (doseq [[label opts redefs reason interrupted? spans]
            [["run-check! throwing at the second check" {:fake/exec-fn (at-second-check (IllegalStateException.))} {}
              :anomalies.agent-environment/provider-threw false checked]
             ["observe-state throwing" {:fake/observe-ms 1 :fake/wait! (fn [_] (throw (IllegalStateException.)))} {}
              :anomalies.agent-environment/provider-threw false
              [[:judge/observe :threw nil] [:judge/snapshot :threw nil] [:judge/call :threw nil]]]
             ["run-check! interrupted at the second check" {:fake/exec-fn (at-second-check (InterruptedException.))}
              {#'world/interrupted thrown-on} :anomalies.agent-environment/provider-interrupted true checked]]]
      (testing (str "given " label " → the spans that ended, then the thrown ones, after the failed receipt")
        (let [log (atom [])
              w (leased-world (faked opts) {:emit! #(swap! log conj [:receipt (:receipt/outcome %) (flag)
                                                                     (:receipt/reason %)])
                                            :spans! #(do (swap! log conj [:batch % (flag)]) nil)})
              result (with-redefs-fn redefs #(judge w (declaration 60 :a :b)))
              set-again (Thread/interrupted)
              [[_ outcome receipt-flag receipt-reason] [kind batch batch-flag]] (take-last 2 @log)
              [timed [summary]] (split-at (dec (count batch)) batch)]
          (is (= [reason interrupted?] [(anomaly/subtype result) set-again]))
          (is (= [:outcome/failed false :batch false] [outcome receipt-flag kind batch-flag]))
          (is (= spans (map (juxt :span/name :span/outcome (comp :check/name :span/attributes)) timed)))
          (is (every? #(m/validate latency/Span %) timed))
          (is (= [:judge/call 1]
                 [(:summary/name summary) (get-in summary [:summary/attributes :judge/snapshots])]))
          (is (= [reason reason reason]
                 [receipt-reason (get-in (last timed) [:span/attributes :judge/reason])
                  (get-in summary [:summary/attributes :judge/reason])])))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-provider-failure-ends-the-judge
  (testing "given an environment gone from the provider → its anomaly, receipted failed"
    (let [w (leased-world (faked {}) {})]
      (fake/forget-namespace! (:controller/provider (:c w)) (namespace-of w))
      (is (= :not-found (:anomaly/type (judge w one-check))))
      (is (= [:outcome/failed] (fx/outcomes w :environment/judge)))
      (is (empty? (in-flight w)))))
  (testing "given a state that fails its schema → the classifier's anomaly"
    (let [w (leased-world (faked {:fake/observed-fn #(assoc % :observed/extra true)}) {})]
      (is (= :anomalies.agent-environment-readiness/invalid-evidence (anomaly/subtype (judge w one-check))))))
  (testing "given a check whose end the provider did not see → the call stays in flight"
    (let [unseen (constantly (anomaly/anomaly :timeout "client timed out" {:call/may-still-run? true}))
          w (leased-world (faked {:fake/exec-fn unseen}) {})]
      (is (= :timeout (:anomaly/type (judge w one-check))))
      (is (= [:environment/judge] (in-flight w)))
      (is (empty? @(:slept w))))))

(deftest ^{:stratum 2} test-a-failed-judges-receipt-says-the-ledger-did-not-record-its-end
  (testing "given a check that failed, and a ledger that refuses only the write after it → its failure, receipted with that step"
    (let [failed (anomaly/anomaly :fault "check failed" {})
          faults (atom {:reads? true})
          w (leased-world (faked {:fake/exec-fn (constantly failed)}) {:ledger (faults/flaky (env/memory-ledger) faults)})]
      (swap! faults assoc :writes 1)
      (is (= failed (judge w one-check)))
      (is (= [[:outcome/failed :fault [{:step/name :step/call-end-recorded :step/outcome :outcome/uncertain}]]]
             (map (juxt :receipt/outcome :receipt/reason :receipt/steps) (faults/receipts-of w :environment/judge))))
      (is (= [:environment/judge] (in-flight w))))))

(deftest ^{:stratum 2} test-invalid-input-is-refused-without-a-receipt
  (let [w (leased-world (faked {}) {})
        before (count @(:receipts w))]
    (is (= [:anomalies.agent-environment/invalid-input :anomalies.agent-environment/invalid-input]
           (map anomaly/subtype [(judge w (declaration 60)) (judge w one-check "exited")])))
    (is (= before (count @(:receipts w))))))

(deftest ^{:stratum 2} test-a-ready-environment-is-judged-from-its-state-and-every-check
  (let [w (leased-world (faked {}) {})
        verdict (judge w (declaration 60 :migrated :seeded))]
    (is (m/validate readiness/Verdict verdict))
    (is (= [true nil 0] (outcome verdict)))
    (is (= [:migrated :seeded] (checks-run w)))
    (is (= [:outcome/applied] (fx/outcomes w :environment/judge)))
    (is (every? #(m/validate env/Receipt %) @(:receipts w)))
    (is (empty? (in-flight w)))
    (testing "given the requester's command exited nonzero → its reason, on the receipt too"
      (is (= [false :reason/command-failed 87] (outcome (judge w one-check 1))))
      (is (= :reason/command-failed (:receipt/reason (last @(:receipts w))))))))

(deftest ^{:stratum 2} test-the-judge-is-refused-without-the-port-or-for-another-environment
  (let [w (leased-world (fn [_] (faults/counting (env/fake-provider) (atom {}) (atom {}))) {})]
    (is (= :anomalies.agent-environment/readiness-unsupported (anomaly/subtype (judge w one-check))))
    (is (= [:outcome/refused] (fx/outcomes w :environment/judge))))
  (testing "given a state naming another environment → refused before any check runs"
    (let [batches (atom [])
          w (leased-world (faked {:fake/observed-fn #(assoc % :observed/environment-uid "another")})
                          {:spans! (kept batches)})]
      (is (= :anomalies.agent-environment/uid-mismatch (anomaly/subtype (judge w one-check))))
      (is (= [[{:judge/attempt 1} {:judge/attempt 1}
               {:judge/snapshots 1 :judge/reason :anomalies.agent-environment/uid-mismatch}]]
             (map #(map :span/attributes (filter :span/name %)) @batches)))
      (is (empty? (checks-run w)))
      (is (= [:outcome/refused] (fx/outcomes w :environment/judge)))))
  (testing "given a state with the environment's UID under another namespace → failed before any check runs"
    (let [w (leased-world (faked {:fake/observed-fn #(assoc % :observed/namespace "mf-another")}) {})]
      (is (= :anomalies.agent-environment/namespace-mismatch (anomaly/subtype (judge w one-check))))
      (is (empty? (checks-run w)))
      (is (= [[:outcome/failed] []] [(fx/outcomes w :environment/judge) (in-flight w)])))))

(deftest ^{:stratum 2} test-a-snapshot-not-ready-is-taken-again-within-the-bounds
  (let [w (leased-world (unready-for 1) {:judge {:judge/retry-interval-seconds 10}})]
    (is (= [true nil 0] (outcome (judge w one-check))))
    (is (= [[10000] [:a :a]] [@(:slept w) (checks-run w)])))
  (doseq [[bounds timeout slept] [[{:judge/max-attempts 3 :judge/retry-interval-seconds 1} 60 [1000 1000]]
                                  [{:judge/retry-interval-seconds 10} 30 [10000 10000]]
                                  [{:judge/max-timeout-seconds 20 :judge/retry-interval-seconds 10} 900 [10000]]]]
    (testing (str "given " bounds " and a " timeout "s declaration → paused " slept ", then the last verdict")
      (let [w (leased-world (unready-for 3600) {:judge bounds})]
        (is (= [false :reason/dependency-unready 84] (outcome (judge w (declaration timeout :a)))))
        (is (= slept @(:slept w)))))))

(deftest ^{:stratum 2} test-a-failed-command-ends-the-judge-after-one-snapshot
  (doseq [[exit-code slept] [[1 []] [0 [10000 10000 10000 10000]]]]
    (testing (str "given command exit " exit-code " and a state never ready → paused " slept)
      (let [w (leased-world (unready-for 3600) {:judge {:judge/max-attempts 5 :judge/retry-interval-seconds 10}})]
        (is (= [false :reason/dependency-unready 84] (outcome (judge w (declaration 60 :a) exit-code))))
        (is (= [slept (inc (count slept))] [@(:slept w) (count (checks-run w))]))))))

(deftest ^{:stratum 2} test-a-pause-cut-short-or-a-cancel-meanwhile-ends-the-judge
  (let [w (leased-world (unready-for 3600) {:sleep! (constantly false)})]
    (is (= [false :reason/dependency-unready 84] (outcome (judge w one-check))))
    (is (= [:a] (checks-run w))))
  (doseq [[act reason] [[#(env/cancel! (:c %) (:a %) (:lease %)) :anomalies.agent-environment/environment-cancelled]
                        [#(swap! (:grants %) update (:entry/grant-id (entry %)) grant/revoke :revocation/operator)
                         :anomalies.agent-environment/grant-inactive]]]
    (testing (str "given " (name reason) " during the pause → refused once it ends, no longer in flight")
      (let [during (promise)
            w (leased-world (unready-for 3600) {:sleep! (fn [_ms] (@during) true)})]
        (deliver during #(act w))
        (is (= reason (anomaly/subtype (judge w one-check))))
        (is (= [:outcome/refused] (fx/outcomes w :environment/judge)))
        (is (empty? (in-flight w)))))))

(deftest ^{:stratum 2} test-what-lands-during-the-retrys-grant-lookup-ends-the-judge
  (doseq [[label act expected receipted]
          [["a cancel" (fn [w _time] (env/cancel! (:c w) (:a w) (:lease w)))
            :anomalies.agent-environment/environment-cancelled :outcome/refused]
           ["the deadline" (fn [_w time] (swap! time #(.plusSeconds ^Instant % 61)))
            [false :reason/dependency-unready 84] :outcome/applied]]]
    (testing (str "given " label " during the retry's grant lookup → the call ends, with no read after it")
      (let [reads (atom 0)
            clock (atom nil)
            paused (atom false)
            w (leased-world (fn [time] (reset! clock time) ((unready-for 3600 reads) time)) {})
            lookup (get-in w [:c :controller/current-grant])
            c (faults/controller-over w (get-in w [:c :controller/ledger])
                                      {:clock (get-in w [:c :controller/clock]) :sleep! (fn [_] (reset! paused true))
                                       :current-grant #(do (when (compare-and-set! paused true false) (act w @clock))
                                                           (lookup %))})
            result (env/judge! c (:a w) (:lease w) one-check nil)]
        (is (= expected (if (anomaly/anomaly? result) (anomaly/subtype result) (outcome result))))
        (is (= [2 [:a] [receipted] []] [@reads (checks-run w) (fx/outcomes w :environment/judge) (in-flight w)]))))))

(deftest ^{:stratum 2} test-a-retrys-grant-lookup-that-fails-settles-the-judge-as-refused
  (doseq [[label thrown] [["an unreadable authority" (RuntimeException. "authority down")]
                          ["an interrupt" (InterruptedException. "stopped")]
                          ["an Error" (AssertionError. "broken")]]]
    (testing (str "given " label " at the retry's grant lookup → receipted refused, nothing in flight, a throw then thrown on")
      (let [paused (atom false)
            w (leased-world (unready-for 3600) {})
            lookup (get-in w [:c :controller/current-grant])
            c (faults/controller-over w (get-in w [:c :controller/ledger])
                                      {:clock (get-in w [:c :controller/clock]) :sleep! (fn [_] (reset! paused true))
                                       :current-grant #(if (compare-and-set! paused true false) (throw thrown) (lookup %))})
            answer (try (env/judge! c (:a w) (:lease w) one-check nil) (catch Throwable t t))
            interrupted? (Thread/interrupted)]
        (if (instance? RuntimeException thrown)
          (is (= :anomalies.agent-environment/grant-unavailable (anomaly/subtype answer)))
          (is (identical? thrown answer)))
        (is (= [[:outcome/refused] [] (instance? InterruptedException thrown)]
               [(fx/outcomes w :environment/judge) (in-flight w) interrupted?]))))))

(deftest ^{:stratum 2} test-a-retrys-lookup-throwable-outlives-a-failed-receipt
  (doseq [[label thrown again?] [["an interrupt" (InterruptedException. "stopped") false]
                                 ["an Error" (AssertionError. "broken") false]
                                 ["an Error the sink throws again" (AssertionError. "broken") true]
                                 ["an unreadable authority" (RuntimeException. "authority down") false]]]
    (testing (str "given " label " at the retry's grant lookup and a receipt sink that throws → "
                  "a lookup throwable thrown with any other sink failure suppressed, else the sink's failure")
      (let [paused (atom false)
            sink-failure (if again? thrown (java.io.IOException. "sink down"))
            w (leased-world (unready-for 3600) {})
            lookup (get-in w [:c :controller/current-grant])
            c (faults/controller-over w (get-in w [:c :controller/ledger])
                                      {:clock (get-in w [:c :controller/clock]) :sleep! (fn [_] (reset! paused true))
                                       :emit! #(if (= :environment/judge (:receipt/operation %))
                                                 (throw sink-failure)
                                                 (swap! (:receipts w) conj %))
                                       :current-grant #(if (compare-and-set! paused true false) (throw thrown) (lookup %))})
            answer (try (env/judge! c (:a w) (:lease w) one-check nil) (catch Throwable t t))
            interrupted? (Thread/interrupted)]
        (if (instance? RuntimeException thrown)
          (is (identical? sink-failure answer))
          (is (= [thrown (if again? [] [sink-failure])] [answer (vec (.getSuppressed ^Throwable answer))])))
        (is (= [[] (instance? InterruptedException thrown)] [(in-flight w) interrupted?]))))))

(deftest ^{:stratum 2} test-a-retrys-lookup-throwable-outlives-a-call-span-that-fails-to-close
  (doseq [[label thrown] [["an interrupt" (InterruptedException. "stopped")]
                          ["an Error" (AssertionError. "broken")]]]
    (testing (str "given " label " at the retry's grant lookup and a clock that consumes any interrupt and fails "
                  "as the call span closes → receipted refused, nothing in flight, the lookup's throwable as it "
                  "was, the flag as the lookup left it and the clock's failure counted")
      (let [paused (atom false)
            looked (atom false)
            clock-failure (RuntimeException. "clock down")
            w (leased-world (unready-for 3600) {})
            lookup (get-in w [:c :controller/current-grant])
            clock (get-in w [:c :controller/clock])
            c (faults/controller-over w (get-in w [:c :controller/ledger])
                                      {:clock #(if (compare-and-set! looked true false)
                                                 (do (Thread/interrupted) (throw clock-failure))
                                                 (clock))
                                       :sleep! (fn [_] (reset! paused true)) :spans! (fn [_] nil)
                                       :current-grant #(if (compare-and-set! paused true false)
                                                         (do (reset! looked true) (throw thrown))
                                                         (lookup %))})
            answer (try (env/judge! c (:a w) (:lease w) one-check nil) (catch Throwable t t))
            interrupted? (Thread/interrupted)]
        (is (= [thrown [] 1]
               [answer (vec (.getSuppressed ^Throwable answer)) (:telemetry/failures (env/telemetry-failures c))]))
        (is (= [[:outcome/refused] [] (instance? InterruptedException thrown)]
               [(fx/outcomes w :environment/judge) (in-flight w) interrupted?]))))))

(deftest ^{:stratum 2} test-a-throw-after-the-retrys-lookup-answered-is-not-an-authority-outage
  (testing "given a clock read that throws once the retry's grant lookup answered → a provider throw, kept in flight"
    (let [paused (atom false)
          looked (atom false)
          w (leased-world (unready-for 3600) {})
          lookup (get-in w [:c :controller/current-grant])
          clock (get-in w [:c :controller/clock])
          c (faults/controller-over w (get-in w [:c :controller/ledger])
                                    {:clock #(if (compare-and-set! looked true false) (throw (RuntimeException. "clock down")) (clock))
                                     :sleep! (fn [_] (reset! paused true))
                                     :current-grant #(do (when (compare-and-set! paused true false) (reset! looked true))
                                                         (lookup %))})
          answer (try (env/judge! c (:a w) (:lease w) one-check nil) (catch Throwable t t))]
      (is (= :anomalies.agent-environment/provider-threw (anomaly/subtype answer)))
      (is (= [[:outcome/failed] [:environment/judge]] [(fx/outcomes w :environment/judge) (in-flight w)])))))

(deftest ^{:stratum 2} test-seconds-too-large-for-milliseconds-still-end-in-a-verdict
  (doseq [[label make-provider options decl expected]
          [["a check timeout" (faked {}) {}
            (assoc-in (declaration 1 :a) [:declaration/checks 0 :check/timeout-seconds] Long/MAX_VALUE) [true nil 0]]
           ["a declaration and cap" (faked {}) {:judge {:judge/max-timeout-seconds Long/MAX_VALUE}}
            (declaration Long/MAX_VALUE :a) [true nil 0]]
           ["a retry interval" (unready-for 3600) {:judge {:judge/retry-interval-seconds Long/MAX_VALUE}} one-check
            [false :reason/dependency-unready 84]]]]
    (testing (str "given " label " of Long/MAX_VALUE seconds → " expected ", receipted, with no pause")
      (let [w (leased-world make-provider options)]
        (is (= expected (outcome (judge w decl))))
        (is (= [[:outcome/applied] []] [(fx/outcomes w :environment/judge) @(:slept w)]))))))

(deftest ^{:stratum 2} test-a-read-slower-than-the-budget-ends-the-judge-within-it
  (let [w (leased-world (fn [time] (env/fake-provider {:fake/observe-ms 60000
                                                       :fake/wait! #(swap! time (fn [t] (.plusMillis ^Instant t %)))}))
                        {})
        clock (get-in w [:c :controller/clock])
        before (inst-ms (clock))]
    (is (= [:timeout :anomalies.agent-environment/observe-timeout]
           ((juxt :anomaly/type anomaly/subtype) (judge w (declaration 1 :a)))))
    (is (= [1000 [:outcome/failed] [] []]
           [(- (inst-ms (clock)) before) (fx/outcomes w :environment/judge) (checks-run w) (in-flight w)]))))

(deftest ^{:stratum 2} test-an-interrupted-judge-settles-in-every-ledger-and-keeps-the-interrupt
  (doseq [[kind make-store] ledger-kinds
          {:keys [label make-provider make-options expected unseen receipted then]}
          [{:label "a read" :expected :anomalies.agent-environment/observe-interrupted :unseen []
            :receipted :outcome/failed :then [true nil 0]
            :make-provider #(faked {:fake/observe-ms 60000
                                    :fake/wait! (once-then (fn [ms] (deliver % true) (Thread/sleep (long ms)))
                                                           identity)})
            :make-options (constantly {})}
           {:label "a check" :expected :anomalies.agent-environment/check-interrupted :unseen [true]
            :receipted :outcome/failed :then [true nil 0]
            :make-provider #(faked {:fake/exec-fn (once-then (fn [_] (deliver % true) @(promise)) exit-0)})
            :make-options (constantly {})}
           {:label "a retry's pause" :expected [false :reason/dependency-unready 84] :unseen []
            :receipted :outcome/applied :then [false :reason/dependency-unready 84]
            :make-provider (constantly (unready-for 3600))
            :make-options #(hash-map :sleep! (once-then (fn [ms] (deliver % true) (controller/pause ms))
                                                        (constantly false)))}]]
    (testing (str "given a " (name kind) " ledger and " label " interrupted → " expected
                  ", settled and receipted, the flag set, the ledger still usable")
      (let [waiting (promise)
            answer (promise)
            w (leased-world (make-provider waiting) (assoc (make-options waiting) :ledger (make-store)))
            judging (Thread. #(deliver answer [(judge w (declaration 120 :a))
                                               (.isInterrupted (Thread/currentThread))]))]
        (.start judging)
        (deref waiting 10000 nil)
        (.interrupt judging)
        (let [[result flag] (deref answer 10000 [:no-answer])]
          (is (= [expected true] [(if (anomaly/anomaly? result) (anomaly/subtype result) (outcome result)) flag]))
          (is (= unseen (unseen-marks w)))
          (is (= then (outcome (judge w (declaration 120 :a)))))
          (is (= [[receipted :outcome/applied] unseen]
                 [(fx/outcomes w :environment/judge) (unseen-marks w)])))))))

(deftest ^{:stratum 2} test-an-exec-answered-interrupted-settles-in-every-ledger-and-keeps-the-interrupt
  (doseq [[kind make-store] ledger-kinds]
    (testing (str "given a " (name kind) " ledger and an exec its provider answered interrupted"
                  " → kept unseen, the flag set")
      (let [interrupted (anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/kubectl-interrupted
                                             "interrupted" {:call/may-still-run? true})
            answered (fn [_] (.interrupt (Thread/currentThread)) interrupted)
            w (leased-world (faked {:fake/exec-fn (once-then answered exit-0)}) {:ledger (make-store)})
            exec #(env/exec! (:c w) (:a w) (:lease w) {:exec/argv ["true"] :exec/timeout-ms 1000})
            result (exec)
            flag (Thread/interrupted)]
        (is (= [:anomalies.agent-environment-kubernetes/kubectl-interrupted true] [(anomaly/subtype result) flag]))
        (is (= [true] (unseen-marks w)))
        (is (= 0 (:exec/exit (exec))))
        (is (= [:outcome/failed :outcome/applied] (fx/outcomes w :environment/exec)))))))

(deftest ^{:stratum 2} test-an-interrupt-while-a-judge-settles-loses-nothing
  (doseq [[kind make-store] (remove (comp #{:memory} first) ledger-kinds)
          [label answer expected receipted unseen]
          [["ready" exit-0 [true nil 0] :outcome/applied []]
           ["its end unseen" (constantly (anomaly/sub-anomaly :unavailable :anomalies.agent-environment/check-interrupted
                                                              "unseen" {:call/may-still-run? true}))
            :anomalies.agent-environment/check-interrupted :outcome/failed [true]]]]
    (testing (str "given a " (name kind) " ledger, a check " label " and the caller interrupted from another thread"
                  " during the settling write → settled, receipted, the flag set")
      (let [faults (atom {:reads? true})
            caller (Thread/currentThread)
            arm (fn [command] (swap! faults assoc :before-write #(.interrupt caller)) (answer command))
            w (leased-world (faked {:fake/exec-fn (once-then arm exit-0)}) {:ledger (faults/flaky (make-store) faults)})
            result (judge w one-check)
            flag (Thread/interrupted)]
        (is (= [expected true] [(if (anomaly/anomaly? result) (anomaly/subtype result) (outcome result)) flag]))
        (is (= [[receipted] unseen] [(fx/outcomes w :environment/judge) (unseen-marks w)]))))))

(deftest ^{:stratum 2} test-a-check-counts-in-flight-until-it-ends
  (let [during (promise)
        w (leased-world (faked {:fake/exec-fn (fn [_] (@during) {:exec/exit 0 :exec/stdout "" :exec/stderr ""})}) {})
        stopped #(some (fn [step] (when (= :step/workload-stopped (:step/name step)) (:step/outcome step)))
                       (:receipt/steps (first (faults/receipts-of w :environment/cancel))))]
    (deliver during #(env/cancel! (:c w) (:a w) (:lease w)))
    (judge w one-check)
    (testing "given a cancel while a check runs → the workload's stop is not reported applied"
      (is (= :outcome/uncertain (stopped))))
    (testing "given the check ended → nothing left counted in flight"
      (is (= 0 (get-in @(:state (:controller/provider (:c w))) [(namespace-of w) :in-flight]))))))

(deftest ^{:stratum 2} test-a-call-ready-at-its-third-snapshot-reports-where-its-time-went
  (let [log (atom [])
        w (leased-world paced {:judge {:judge/retry-interval-seconds 5}
                               :emit! #(swap! log conj [:receipt %]) :spans! #(do (swap! log conj [:batch %]) nil)})
        part (fn [attempt span-name parent ms & [attributes]]
               {:span/name span-name :span/parent parent :span/ms ms :span/bucket (latency/bucket ms)
                :span/attributes (merge {:judge/attempt attempt} attributes)})
        attempt-spans (fn [attempt]
                        (cond-> [(part attempt :judge/observe :judge/snapshot 100)
                                 (part attempt :judge/check :judge/snapshot 400
                                       {:check/name :a :check/kind :check/command})
                                 (part attempt :judge/snapshot :judge/call 500)]
                          (< attempt 3) (conj (part attempt :judge/pause :judge/call 5000))))
        _ (is (= [true nil 0] (outcome (judge w one-check))))
        [[receipt-kind receipt] [batch-kind batch]] (take-last 2 @log)
        [spans [call summary]] (split-at 11 batch)]
    (testing "given a judged call → one batch, after its receipt"
      (is (= [:receipt :environment/judge :outcome/applied :batch]
             [receipt-kind (:receipt/operation receipt) (:receipt/outcome receipt) batch-kind]))
      (is (= 1 (count (filter #(= :batch (first %)) @log)))))
    (is (= (mapcat attempt-spans [1 2 3]) (map #(dissoc % :span/start-ms :span/end-ms) spans)))
    (is (every? #(m/validate latency/Span %) (concat spans [call])))
    (is (= [11500 :latency/waiting {:judge/snapshots 3}] ((juxt :span/ms :span/bucket :span/attributes) call)))
    (is (= {:summary/name :judge/call :summary/ms 11500 :summary/bucket :latency/waiting
            :summary/parts {:judge/observe {:part/ms 300 :part/share (double 300/11500)}
                            :judge/check {:part/ms 1200 :part/share (double 1200/11500)}
                            :judge/pause {:part/ms 10000 :part/share (double 10000/11500)}}
            :summary/largest :judge/pause :summary/attributes {:judge/snapshots 3}}
           summary))))

(deftest ^{:stratum 2} test-without-a-spans-port-the-judge-times-nothing
  (let [timings (atom 0)
        timed latency/timed
        counting (fn [& args] (swap! timings inc) (apply timed args))]
    (with-redefs [latency/timed counting]
      (testing "given no :spans! → no timing, the same verdict, nothing counted as failed"
        (let [w (leased-world (faked {}) {})]
          (is (= [true nil 0] (outcome (judge w one-check))))
          (is (= [0 {:telemetry/failures 0 :telemetry/last nil}] [@timings (env/telemetry-failures (:c w))]))))
      (testing "given a :spans! → the call is timed"
        (judge (leased-world (faked {}) {:spans! (kept (atom []))}) one-check)
        (is (pos? @timings)))))
  (testing "given a :spans! that is not a function → invalid input, naming it"
    (let [w (fx/world (env/fake-provider) :isolation/shared-kernel)
          refused (faults/controller-over w (get-in w [:c :controller/ledger]) {:spans! :not-a-function})]
      (is (= :invalid-input (:anomaly/type refused)))
      (is (contains? (me/humanize (get-in refused [:anomaly/data :explain])) :spans!)))))

(deftest ^{:stratum 2} test-a-failing-spans-port-is-counted-and-changes-nothing
  (doseq [[label spans! kind reason] [["throws" (fn [_] (throw (RuntimeException. "sink down")))
                                       :fault :anomalies.agent-environment/spans-refused]
                                      ["returns an anomaly" (fn [_] (anomaly/anomaly :unavailable "sink down" {}))
                                       :unavailable nil]]]
    (testing (str "given a :spans! that " label " → the verdict and receipt as without it, the failure counted")
      (let [w (leased-world (faked {}) {:spans! spans!})
            verdicts [(outcome (judge w one-check)) (outcome (judge w one-check))]
            {:telemetry/keys [failures last]} (env/telemetry-failures (:c w))]
        (is (= [[true nil 0] [true nil 0]] verdicts))
        (is (= [:outcome/applied :outcome/applied] (fx/outcomes w :environment/judge)))
        (is (= [2 kind reason] [failures (:anomaly/type last) (anomaly/subtype last)]))))))

(deftest ^{:stratum 2} test-a-span-that-cannot-be-timed-changes-nothing-but-the-batch
  (let [timed latency/timed
        judged (fn [broken]
                 (let [batches (atom [])
                       w (leased-world (unready-for 1) {:judge {:judge/retry-interval-seconds 10} :spans! (kept batches)})
                       verdict (with-redefs [latency/timed (fn [clock keep! failed! fields thunk]
                                                             (let [[clock keep!] (broken fields clock keep!)]
                                                               (timed clock keep! failed! fields thunk)))]
                                 (judge w (declaration 60 :a)))]
                   {:same [(outcome verdict) (in-flight w) @(:slept w) (checks-run w) (Thread/interrupted)
                           (map #(select-keys % [:receipt/outcome :receipt/reason :receipt/steps])
                                (faults/receipts-of w :environment/judge))]
                    :spans (keep :span/name (first @batches))
                    :failures (env/telemetry-failures (:c w))}))
        failing (fn [f read-number]
                  (let [reads (atom 0)] #(if (= read-number (swap! reads inc)) (throw (RuntimeException. "down")) (f))))
        whole (judged (fn [_ clock keep!] [clock keep!]))]
    (is (= [[true nil 0] [] [10000] [:a :a] false] (butlast (:same whole))))
    (doseq [span-name [:judge/observe :judge/check :judge/snapshot :judge/pause :judge/call]
            [label breaking] [["opens" (fn [clock keep!] [(failing clock 1) keep!])]
                              ["closes" (fn [clock keep!] [(failing clock 2) keep!])]
                              ["is kept" (fn [clock _] [clock (fn [_] (throw (RuntimeException. "down")))])]]]
      (testing (str "given a failure as each " span-name " span " label
                    " → the verdict and receipt as without it, nothing in flight, the failure counted")
        (let [{:keys [same spans failures]} (judged (fn [fields clock keep!]
                                                      (if (= span-name (:span/name fields)) (breaking clock keep!) [clock keep!])))
              last-failure (:telemetry/last failures)]
          (is (= (:same whole) same))
          (is (= (if (= :judge/call span-name) [] (remove #{span-name} (:spans whole))) spans))
          (is (= [(count (filter #{span-name} (:spans whole))) :anomalies.agent-environment/span-lost span-name]
                 [(:telemetry/failures failures) (anomaly/subtype last-failure)
                  (get-in last-failure [:anomaly/data :span/name])])))))
    (testing "given a clock interrupted as the call span closes → the verdict, and the flag set again"
      (let [{[verdict _ _ _ flag] :same} (judged (fn [fields clock keep!]
                                                   [clock (if (= :judge/call (:span/name fields))
                                                            (fn [_] (throw (InterruptedException. "stopped")))
                                                            keep!)]))]
        (is (= [[true nil 0] true] [verdict flag]))))))

(deftest ^{:stratum 2} test-an-interrupt-as-a-span-closes-stops-the-judge-as-any-interrupt-does
  (let [timed latency/timed
        interrupted-in (fn [options closing]
                         (let [w (leased-world (unready-for 1) (merge {:judge {:judge/retry-interval-seconds 1 :judge/max-attempts 2}
                                                                       :sleep! controller/pause} options))
                               verdict (with-redefs [latency/timed (fn [clock keep! failed! fields thunk]
                                                                     (timed clock (closing fields keep!) failed! fields thunk))]
                                         (judge w (declaration 60 :a)))]
                           [(outcome verdict) (checks-run w) (in-flight w) (Thread/interrupted)]))
        in-the-pause (interrupted-in {:sleep! (fn [ms] (.interrupt (Thread/currentThread)) (controller/pause ms))}
                                     (fn [_ keep!] keep!))]
    (testing "given an interrupt in the pause → the call ends there, and the flag is set again"
      (is (= [[:a] [] true] (rest in-the-pause))))
    (testing "given one that a snapshot's span meets as it closes → the same end"
      (is (= in-the-pause
             (interrupted-in {:spans! (constantly nil)}
                             (fn [fields keep!]
                               (if (= :judge/snapshot (:span/name fields))
                                 (fn [_] (throw (InterruptedException. "stopped")))
                                 keep!))))))))

(deftest ^{:stratum 2} test-a-judge-call-that-never-answers-blocks-no-cleanup
  (let [entered (promise)
        release (promise)
        answer (promise)
        w (leased-world (faked {:fake/observe-ms 1 :fake/wait! (fn [_ms] (deliver entered true) @release)}) {})]
    (doto (Thread. #(deliver answer (judge w one-check))) (.setDaemon true) .start)
    (deref entered 10000 nil)
    (testing "given a judge call whose read has not returned → a cancel is unconfirmed, a release applied"
      (is (= [:environment/judge] (in-flight w)))
      (is (= {:call/outcome :outcome/uncertain} (env/cancel! (:c w) (:a w) (:lease w))))
      (is (= {:call/outcome :outcome/applied} (env/release! (:c w) (:a w) (:lease w))))
      (is (= [:state/released []] [(:entry/state (entry w)) (in-flight w)])))
    (deliver release true)
    (testing "given the read returns after the release → the call ends, failed, and is receipted"
      (is (anomaly/anomaly? (deref answer 10000 :no-answer)))
      (is (= [:outcome/failed] (fx/outcomes w :environment/judge))))))
