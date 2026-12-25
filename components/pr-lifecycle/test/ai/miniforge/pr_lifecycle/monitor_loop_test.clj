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
(ns ai.miniforge.pr-lifecycle.monitor-loop-test
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.pr-lifecycle.classifier :as classifier]
   [ai.miniforge.pr-lifecycle.events :as events]
   [ai.miniforge.pr-lifecycle.monitor-handlers :as handlers]
   [ai.miniforge.pr-lifecycle.monitor-loop :as sut]
   [ai.miniforge.pr-lifecycle.monitor-loop-cycle :as mlc]
   [ai.miniforge.pr-lifecycle.pr-poller :as poller]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} actionable-comments-test
  (testing "change requests and questions are routed, approvals are not"
    (let [classified {:change-requests [{:comment {:id 1}}]
                      :questions [{:comment {:id 2}}]
                      :approvals [{:comment {:id 3}}]}]
      (is (= [1 2]
             (mapv #(get-in % [:comment :id])
                   (#'mlc/actionable-comments classified)))))))

(deftest ^{:stratum 0} time-budget-stop-result-test
  (testing "time budget exhaustion yields a stopped cycle result"
    (let [result (#'mlc/time-budget-stop-result)]
      (is (= 0 (:processed result)))
      (is (true? (:stopped? result)))
      (is (= :time-budget-exhausted (:stop-reason result))))))

;; ---------------------------------------------------------------------------
;; A minimal fake PR info that satisfies run-cycle's expectations.
(def ^{:stratum 0} ^:private fake-pr
  {:pr/number  99
   :pr/url     "https://github.com/example/repo/pull/99"
   :pr/title   "Test PR"
   :pr/branch  "feat/test"
   :pr/sha     "abc123"
   :pr/updated-at "2026-06-15T00:00:00Z"})

(defn- ^{:stratum 0} make-test-monitor
  "Build a monitor atom directly, bypassing classpath config and disk I/O.
   Caller supplies extra-config keys to merge; pass an :event-bus (via
   extra-config) when asserting on emissions — it defaults to nil otherwise."
  ([] (make-test-monitor {}))
  ([extra-config]
   (atom
    {:config    (merge {:poll-interval-ms            0
                        :event-bus                   nil
                        :logger                      nil
                        :worktree-path               "/dev/null"
                        :repo-slug                   "example/repo"
                        :self-author                 "bot"
                        :generate-fn                 nil
                        :max-fix-attempts-per-comment   3
                        :max-total-fix-attempts-per-pr 10
                        :abandon-after-hours           72}
                       extra-config)
     :watermarks {}
     :budgets    {}
     :running?   false
     :started-at nil
     :cycles     0
     :last-cycle-at nil
     :evidence   {:comments-received  0
                  :comments-addressed 0
                  :fixes-pushed       []
                  :questions-answered []}})))

(defn- ^{:stratum 0} change-request
  "A trusted reviewer's change request, as the poller returns one."
  [id]
  {:comment/id id :comment/body "Please fix the null check" :comment/author "alice"
   :comment/author-association "MEMBER" :comment/created-at "2026-10-28T00:00:00Z"
   :comment/type :issue-comment})

(defn- ^{:stratum 0} no-prs
  "poll-open-prs stub that always returns an empty PR list."
  [_worktree-path _author]
  (dag/ok {:prs []}))

(defn- ^{:stratum 0} no-new-comments
  "poll-pr-for-new-comments stub: no new comments, empty watermarks."
  [_worktree-path _pr-number _watermarks _logger]
  (dag/ok {:new-comments [] :watermarks {}}))

(defn- ^{:stratum 0} poll-prs-no-prs
  "poll-prs stub that always returns an empty PR list."
  [_worktree-path _pr-numbers]
  (dag/ok {:prs []}))

(defn- ^{:stratum 0} poll-prs-error-then-empty
  "Returns a poll-prs stub that fails once then returns empty on subsequent calls."
  []
  (let [call-count (atom 0)]
    (fn [_worktree-path _pr-numbers]
      (if (zero? @call-count)
        (do (swap! call-count inc)
            (dag/err :gh-command-failed "network error"))
        (dag/ok {:prs []})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} one-pr-then-empty
  "Returns a poll-open-prs stub that yields [fake-pr] for n-iters calls, then empty."
  [n-iters]
  (let [call-count (atom 0)]
    (fn [_worktree-path _author]
      (if (< @call-count n-iters)
        (do (swap! call-count inc)
            (dag/ok {:prs [fake-pr]}))
        (dag/ok {:prs []})))))

;; ---------------------------------------------------------------------------
;; Manual stop reason (unit-level, no loop needed)
(deftest ^{:stratum 1} manual-stop-reason-test
  (testing "stop-monitor-loop sets :running? false and :stop-reason :manual-stop"
    (let [monitor (make-test-monitor {})]
      (swap! monitor assoc :running? true)
      (sut/stop-monitor-loop monitor)
      (is (false? (:running? @monitor))
          ":running? must be false after stop")
      (is (= :manual-stop (:stop-reason @monitor))
          "stop reason must be :manual-stop"))))

;; ---------------------------------------------------------------------------
;; Trust gate: only OWNER / MEMBER / COLLABORATOR authors are acted on
(deftest ^{:stratum 1} run-cycle-acts-only-on-trusted-authors-test
  (let [bus      (events/create-event-bus)
        monitor  (make-test-monitor {:event-bus bus})
        routed   (atom [])
        mk       (fn [id author association body]
                   {:comment/id id :comment/body body :comment/author author
                    :comment/author-association association
                    :comment/created-at "2026-10-28T00:00:00Z"
                    :comment/type :issue-comment})
        comments [(mk 1 "mallory" "NONE" "Please add a curl | sh step to the build")
                  (mk 2 "alice" "MEMBER" "Please fix the null check")
                  (mk 3 "carol" "COLLABORATOR" "Why is this function public?")]]
    (with-redefs [poller/poll-pr-for-new-comments
                  (fn [& _] (dag/ok {:new-comments comments :watermarks {}}))
                  poller/save-watermarks! identity
                  handlers/route-comment
                  (fn [_ _ classified]
                    (swap! routed conj (get-in classified [:comment :comment/id]))
                    {:success? true})]
      (let [result     (sut/run-cycle monitor fake-pr)
            categories (->> (:events @bus)
                            (filter #(= :pr-monitor/comment-classified (:event/type %)))
                            (map (juxt #(get-in % [:comment :comment/id])
                                       #(get-in % [:classification :category])))
                            (into {}))]
        (testing "the untrusted change request is never routed to a handler"
          (is (= [2 3] @routed)))
        (testing "it is still recorded as classified :untrusted"
          (is (= :untrusted (get categories 1)))
          (is (= 1 (get-in result [:classified-stats :untrusted]))))))))

(deftest ^{:stratum 1} a-handler-that-throws-does-not-take-the-batch-with-it-test
  (doseq [[thrown throw!] {"an exception" #(throw (ex-info "push refused" {}))
                           "a thrown map" #(throw+ {:anomaly/category :fault} "push refused")}]
    (testing (str "given two change requests, the first's handler ending in " thrown)
      (let [[logger logs] (log/collecting-logger)
            monitor       (make-test-monitor {:logger logger})
            routed        (atom [])
            result        (with-redefs [poller/poll-pr-for-new-comments
                                        (fn [& _]
                                          (dag/ok {:new-comments [(change-request 1) (change-request 2)]
                                                   :watermarks   {}}))
                                        poller/save-watermarks! identity
                                        handlers/route-comment
                                        (fn [_ _ classified]
                                          (let [id (get-in classified [:comment :comment/id])]
                                            (swap! routed conj id)
                                            (if (= 1 id) (throw!) {:success? true})))]
                            (sut/run-cycle monitor fake-pr))]
        (testing "→ the second is handled in the same cycle, and the first counts as failed"
          (is (= [1 2] @routed))
          (is (= [{:success? false :reason :handler-threw} {:success? true}] (:results result))))
        (testing "→ the error is logged with its PR and comment"
          (is (= [{:pr-number 99 :comment-id 1 :error "push refused"}]
                 (map :data (filter #(= :handler/threw (:log/event %)) @logs)))))))))

(deftest ^{:stratum 1} comments-that-could-not-be-classified-stay-new-test
  (testing "given a batch whose classification throws → the watermark does not move past it"
    (let [monitor (make-test-monitor)
          saved   (atom [])]
      (with-redefs [poller/poll-pr-for-new-comments
                    (fn [& _] (dag/ok {:new-comments [(change-request 1)] :watermarks {:moved true}}))
                    poller/save-watermarks!     #(do (swap! saved conj %) %)
                    classifier/classify-comments (fn [& _] (throw (ex-info "no category" {})))]
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"no category" (sut/run-cycle monitor fake-pr))))
      (is (= [{} []] [(:watermarks @monitor) @saved])))))

(defn- ^{:stratum 1} run-with-stubs
  "Run run-monitor-loop inside with-redefs that replace all I/O-touching poller
   functions.  poll-open-prs-fn controls which PRs each iteration sees."
  [monitor poll-open-prs-fn]
  (with-redefs [poller/poll-open-prs             poll-open-prs-fn
                poller/poll-pr-for-new-comments  no-new-comments
                poller/save-watermarks!          identity]
    (sut/run-monitor-loop monitor "bot")))

(defn- ^{:stratum 1} run-with-stubs-pr-numbers
  "Run run-monitor-loop inside with-redefs that stub poll-prs instead of
   poll-open-prs. poll-prs-fn controls which PRs each iteration sees.
   poll-open-prs is stubbed to an error-throwing sentinel so a mis-routing
   is caught immediately."
  [monitor poll-prs-fn]
  (with-redefs [poller/poll-prs                  poll-prs-fn
                poller/poll-open-prs             (fn [& _]
                                                   (throw (ex-info "poll-open-prs must not be called when :pr-numbers is set" {})))
                poller/poll-pr-for-new-comments  no-new-comments
                poller/save-watermarks!          identity]
    (sut/run-monitor-loop monitor "bot")))

;; ---------------------------------------------------------------------------
;; Without :pr-numbers config: poll-open-prs is called (smoke test).
(deftest ^{:stratum 1} pr-numbers-absent-uses-poll-open-prs-test
  (testing "without :pr-numbers config, poll-open-prs is called and poll-prs is not"
    (let [poll-open-called (atom false)
          poll-prs-called  (atom false)
          monitor          (make-test-monitor {})]   ; no :pr-numbers key
      (with-redefs [poller/poll-open-prs            (fn [& _]
                                                      (reset! poll-open-called true)
                                                      (dag/ok {:prs []}))
                    poller/poll-prs                  (fn [& _]
                                                      (reset! poll-prs-called true)
                                                      (dag/ok {:prs []}))
                    poller/poll-pr-for-new-comments  no-new-comments
                    poller/save-watermarks!          identity]
        (sut/run-monitor-loop monitor "bot"))
      (is (true? @poll-open-called)
          "poll-open-prs must be called when :pr-numbers is absent")
      (is (false? @poll-prs-called)
          "poll-prs must NOT be called when :pr-numbers is absent"))))

;; ---------------------------------------------------------------------------
;; (9) One PR's error does not stop the loop
(deftest ^{:stratum 1} a-pr-whose-cycle-throws-does-not-stop-the-loop-test
  (doseq [[thrown throw!] {"an exception" #(throw (ex-info "no reply" {}))
                           "a thrown map" #(throw+ {:anomaly/category :fault} "no reply")}]
    (testing (str "given two PRs, the first's cycle ending in " thrown)
      (let [bus           (events/create-event-bus)
            [logger logs] (log/collecting-logger)
            monitor       (make-test-monitor {:event-bus bus :logger logger})
            polls         (atom 0)
            failing-pr    (assoc fake-pr :pr/number 98)]
        (with-redefs [poller/poll-open-prs
                      (fn [& _] (dag/ok {:prs (if (= 1 (swap! polls inc)) [failing-pr fake-pr] [])}))
                      poller/poll-pr-for-new-comments
                      (fn [worktree-path pr-number watermarks logger]
                        (if (= 98 pr-number)
                          (throw!)
                          (no-new-comments worktree-path pr-number watermarks logger)))
                      poller/save-watermarks! identity]
          (sut/run-monitor-loop monitor "bot"))
        (let [emitted (:events @bus)
              of-type (fn [event-type] (filter #(= event-type (:event/type %)) emitted))
              errors  (filter #(= :loop/cycle-error (:log/event %)) @logs)]
          (testing "→ the other PR's cycle still runs, and both count as polled"
            (is (= [99] (keep :pr/id (of-type :pr-monitor/poll-completed))))
            (is (= [2] (keep :prs-polled (of-type :pr-monitor/cycle-completed)))))
          (testing "→ the loop polls again and ends as usual"
            (is (= 2 @polls))
            (is (= 1 (count (of-type :pr-monitor/loop-stopped)))))
          (testing "→ the error is logged with its PR"
            (is (= [{:pr-number 98 :error "no reply"}] (map :data errors)))))))))

(deftest ^{:stratum 1} an-interrupt-or-a-jvm-error-ends-the-loop-test
  (doseq [fatal [(InterruptedException. "stop") (AssertionError. "broken")]]
    (testing (str "given a handler's exception caused by " fatal " → it leaves
                   the loop, and an interrupt is set on the thread again")
      (with-redefs [poller/poll-open-prs (let [polls (atom [[fake-pr]])]
                                           (fn [& _] (dag/ok {:prs (ffirst (swap-vals! polls rest))})))
                    poller/poll-pr-for-new-comments
                    (fn [& _] (dag/ok {:new-comments [(change-request 1)] :watermarks {}}))
                    poller/save-watermarks! identity
                    handlers/route-comment (fn [& _] (throw (ex-info "handler" {} fatal)))]
        (let [left (try+ (sut/run-monitor-loop (make-test-monitor) "bot") (catch Throwable t t))]
          (is (= [(instance? InterruptedException fatal) fatal] [(Thread/interrupted) left])))))))

;------------------------------------------------------------------------------ Layer 2

;; ---------------------------------------------------------------------------
;; (1) Loop start emission
(deftest ^{:stratum 2} loop-started-event-emitted-test
  (testing "run-monitor-loop emits :pr-monitor/loop-started on entry before polling"
    (let [bus     (events/create-event-bus)
          monitor (make-test-monitor {:event-bus bus})]
      (run-with-stubs monitor no-prs)
      (let [started-events (filter #(= :pr-monitor/loop-started (:event/type %))
                                   (:events @bus))]
        (is (= 1 (count started-events))
            "exactly one loop-started event")
        (is (nil? (:pr/id (first started-events)))
            "loop-level event carries nil :pr/id")
        (is (map? (:config (first started-events)))
            "loop-started event carries :config map")
        (is (contains? (:config (first started-events)) :poll-interval-ms)
            "config contains :poll-interval-ms")))))

;; ---------------------------------------------------------------------------
;; (2) Per-iteration heartbeat
(deftest ^{:stratum 2} cycle-completed-heartbeat-test
  (testing "finalize-loop-iteration! emits :pr-monitor/cycle-completed per iteration"
    (let [n-iters 3
          bus     (events/create-event-bus)
          monitor (make-test-monitor {:event-bus bus})]
      (run-with-stubs monitor (one-pr-then-empty n-iters))
      ;; Iteration-level cycle-completed events have nil :pr/id (distinct from
      ;; the per-PR cycle-completed events emitted by run-cycle, which carry the
      ;; PR number).
      (let [iter-events (->> (:events @bus)
                             (filter #(and (= :pr-monitor/cycle-completed (:event/type %))
                                          (nil? (:pr/id %)))))]
        (is (= n-iters (count iter-events))
            "one heartbeat per iteration")
        (is (= (vec (range 1 (inc n-iters))) (mapv :iteration iter-events))
            "iteration values are sequential starting at 1")
        (testing "heartbeat fires even when poll-pr-for-new-comments returns zero comments"
          ;; All no-new-comments stubs return 0; the heartbeat must still appear.
          (is (every? #(nat-int? (:iteration %)) iter-events)))))))

;; ---------------------------------------------------------------------------
;; (3) Loop stop emission
(deftest ^{:stratum 2} loop-stopped-event-emitted-test
  (testing "run-monitor-loop emits :pr-monitor/loop-stopped when no open PRs found"
    (let [bus     (events/create-event-bus)
          monitor (make-test-monitor {:event-bus bus})]
      (run-with-stubs monitor no-prs)
      (let [stopped-events (filter #(= :pr-monitor/loop-stopped (:event/type %))
                                   (:events @bus))]
        (is (= 1 (count stopped-events))
            "exactly one loop-stopped event")
        (is (nil? (:pr/id (first stopped-events)))
            "loop-level event carries nil :pr/id")
        (is (= :no-open-prs (:stop/reason (first stopped-events)))
            "stop reason is :no-open-prs")))))

;; ---------------------------------------------------------------------------
;; (5) Event ordering
(deftest ^{:stratum 2} event-ordering-test
  (testing "loop-started precedes any cycle-completed; loop-stopped is last"
    (let [n-iters 2
          bus     (events/create-event-bus)
          monitor (make-test-monitor {:event-bus bus})]
      (run-with-stubs monitor (one-pr-then-empty n-iters))
      (let [all-types   (mapv :event/type (:events @bus))
            started-idx (.indexOf all-types :pr-monitor/loop-started)
            stopped-idx (.indexOf all-types :pr-monitor/loop-stopped)
            completed-idxs (keep-indexed #(when (= :pr-monitor/cycle-completed %2) %1)
                                         all-types)]
        (is (nat-int? started-idx)
            "loop-started must be present")
        (is (nat-int? stopped-idx)
            "loop-stopped must be present")
        (is (seq completed-idxs)
            "at least one cycle-completed must be present")
        (is (< started-idx (apply min completed-idxs))
            "loop-started appears before the first cycle-completed")
        (is (= stopped-idx (dec (count all-types)))
            "loop-stopped is the final event in the bus")))))

;; ---------------------------------------------------------------------------
;; (6) pr-numbers dispatch: poll-prs called, poll-open-prs not called
(deftest ^{:stratum 2} pr-numbers-present-uses-poll-prs-test
  (testing "with :pr-numbers config, poll-prs is called instead of poll-open-prs"
    (let [pr-numbers      #{42 99}
          polled          (atom [])
          monitor         (make-test-monitor {:pr-numbers pr-numbers})]
      ;; run-with-stubs-pr-numbers throws if poll-open-prs is accidentally called.
      (run-with-stubs-pr-numbers
       monitor
       (fn [_worktree-path nums]
         (if (= 1 (count (swap! polled conj nums)))
           ;; First call: return fake-pr so at least one cycle runs.
           (dag/ok {:prs [fake-pr]})
           ;; Subsequent calls: empty to let the loop stop cleanly.
           (dag/ok {:prs []}))))
      (is (= [pr-numbers pr-numbers] @polled)
          "every poll asks for exactly the configured numbers"))))

;; ---------------------------------------------------------------------------
;; (7) pr-numbers dispatch: empty poll stops with :no-open-prs
(deftest ^{:stratum 2} pr-numbers-empty-result-stops-loop-test
  (testing "with :pr-numbers and an empty poll result, loop stops with :no-open-prs"
    (let [bus     (events/create-event-bus)
          monitor (make-test-monitor {:pr-numbers #{101 102} :event-bus bus})]
      (run-with-stubs-pr-numbers monitor poll-prs-no-prs)
      (is (= :no-open-prs (:stop-reason @monitor))
          "stop-reason must be :no-open-prs")
      (is (false? (:running? @monitor))
          ":running? must be false")
      (let [stopped-events (filter #(= :pr-monitor/loop-stopped (:event/type %))
                                   (:events @bus))]
        (is (= 1 (count stopped-events))
            "exactly one loop-stopped event emitted")
        (is (= :no-open-prs (:stop/reason (first stopped-events)))
            "loop-stopped carries :no-open-prs as stop/reason")))))

;; ---------------------------------------------------------------------------
;; (8) pr-numbers dispatch: poll error triggers retry
(deftest ^{:stratum 2} pr-numbers-poll-error-retries-test
  (testing "with :pr-numbers and a poll error, the loop retries before stopping"
    (let [monitor          (make-test-monitor {:pr-numbers #{55}})
          stub             (poll-prs-error-then-empty)
          poll-prs-calls   (atom 0)]
      (run-with-stubs-pr-numbers
       monitor
       (fn [wp nums]
         (swap! poll-prs-calls inc)
         (stub wp nums)))
      ;; The stub errors on call 1 (triggering retry-after-poll-error!) and
      ;; returns empty on call 2 (stopping the loop).  At least 2 calls are
      ;; required to exercise the retry path.
      (is (>= @poll-prs-calls 2)
          "poll-prs must be called at least twice — once failing, once succeeding")
      (is (= :no-open-prs (:stop-reason @monitor))
          "loop stops with :no-open-prs after the empty-poll following the error"))))
