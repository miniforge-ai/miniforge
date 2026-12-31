;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.reliability.dependency-batch-test
  "Exercise probe ordering at the public engine boundary."
  (:require [ai.miniforge.event-stream.interface :as es]
            [ai.miniforge.failure-classifier.interface :as failure]
            [ai.miniforge.reliability.interface :as rel]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} incident [at]
  (assoc (failure/classify-record {:error/message "Claude 429"})
         :dependency/observed-at at))

(defn- ^{:stratum 0} probe [start end]
  {:dependency/id :anthropic :dependency/probe-started-at start
   :dependency/recovered-at end})

(defn- ^{:stratum 0} compute! [engine incidents probes]
  (get-in (rel/compute-cycle! engine {:dependency/incidents incidents
                                      :dependency/recoveries probes})
          [:dependency-health :anthropic]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} outage [at]
  (assoc (incident at) :dependency/class :outage))

(deftest ^{:stratum 1} a-probe-may-only-clear-an-earlier-incident
  (let [engine (rel/create-engine nil)
        earlier #inst "2026-12-28T10:00:00Z"
        start #inst "2026-12-28T10:01:00Z"
        later #inst "2026-12-28T10:02:00Z"
        check (probe start later)]
    (is (nil? (compute! engine [] [check])))
    (let [row (compute! engine [(incident earlier) (incident start)] [check])]
      (is (= :degraded (:dependency/status row)))
      (is (= 1 (:dependency/failure-count row)))
      (is (= start (:dependency/last-observed-at row)))
      (is (= row (compute! engine [] [check])) "a delayed check cannot clear the newer incident"))
    (is (= :healthy (:dependency/status (compute! engine [] [(probe later later)]))))))

(deftest ^{:stratum 1} invalid-probe-times-never-become-explicit-recoveries
  (let [engine (rel/create-engine nil)
        at #inst "2026-12-28T10:00:00Z"
        end #inst "2026-12-28T10:02:00Z"
        row (compute! engine [(incident at)] [])]
    (is (= :degraded (:dependency/status row)))
    (doseq [bad [(probe nil end) (probe "missing" end) (probe end at) (probe end nil)]]
      (is (= row (compute! engine [] [bad (probe at end)]))))
    (is (= :healthy (:dependency/status
                     (compute! engine [] [(dissoc (probe at end) :dependency/probe-started-at)]))))))

(deftest ^{:stratum 1} test-success-needs-the-same-provider-and-retryable-evidence
  (let [engine (rel/create-engine nil)
        at #inst "2026-12-28T10:00:00Z"
        later #inst "2026-12-28T10:02:00Z"
        check (probe later later)
        earlier (incident at)
        row (compute! engine [earlier] [])]
    (is (= row (compute! engine [] [(assoc check :dependency/id :openai)])))
    (let [blocked (assoc earlier :dependency/retryability :operator-action)
          current (compute! engine [blocked] [check])]
      (is (= 1 (:dependency/failure-count current)))
      (is (= :operator-action-required (:dependency/status current)))
      (is (= current (compute! engine [] [check]))))))

(deftest ^{:stratum 1} test-incomparable-evidence-cannot-prove-recovery
  (let [engine (rel/create-engine nil)
        at #inst "2000-01-01T10:00:00Z"
        check (probe at at)
        row (compute! engine [(incident "missing")] [check "bad" nil])]
    (is (inst? (:dependency/last-observed-at row)))
    (is (= :degraded (:dependency/status row)))
    (is (= row (compute! engine [] [check])))))

(deftest ^{:stratum 1} test-a-late-delivery-cannot-evict-a-newer-failure
  (let [engine (rel/create-engine nil {:dependency-health {:window-size 1}})
        early #inst "2026-12-28T10:00:00Z"
        start #inst "2026-12-28T10:01:00Z"
        late #inst "2026-12-28T10:02:00Z"
        row (compute! engine [(incident late)] [])]
    (is (= row (compute! engine [(incident early)] [])))
    (is (= row (compute! engine [(incident early)] [(probe start late)])))))

(deftest ^{:stratum 1} test-overflowing-times-cannot-clear-an-incident
  (let [engine (rel/create-engine nil)
        at #inst "2000-01-01T10:00:00Z"
        bad java.time.Instant/MAX
        row (compute! engine [(incident at)] [])]
    (is (= row (compute! engine [] [(probe bad bad) (probe at bad)])))
    (let [current (compute! engine [(incident bad)] [(probe at at)])]
      (is (= 2 (:dependency/failure-count current)))
      (is (instance? java.util.Date (:dependency/last-observed-at current))))))

(deftest ^{:stratum 1} test-an-initial-probe-fences-late-provider-failures
  (let [engine (rel/create-engine nil)
        early #inst "2026-12-28T10:00:00Z"
        start #inst "2026-12-28T10:01:00Z"
        success (probe start start)]
    (is (nil? (compute! engine [] [success])))
    (is (nil? (compute! engine [(incident early)] [])))
    (is (= :degraded (:dependency/status (compute! engine [(incident start)] []))))
    (let [row (compute! engine [] [{:dependency/id :anthropic}])]
      (is (= :healthy (:dependency/status row)))
      (is (= row (compute! engine [(incident early)] []))))))

(deftest ^{:stratum 1} test-vendor-comes-from-the-first-named-incident
  (let [engine (rel/create-engine nil)
        early #inst "2026-12-28T10:00:00Z"
        start #inst "2026-12-28T10:01:00Z"]
    (compute! engine [] [{:dependency/id :anthropic :failure/source :external-provider}])
    (is (= :anthropic (:dependency/vendor (compute! engine [(incident early)] []))))
    (is (= :healthy (:dependency/status (compute! engine [] [(probe start start)]))))))

(deftest ^{:stratum 1} test-a-reversed-submillisecond-probe-is-invalid
  (let [engine (rel/create-engine nil)
        start (java.time.Instant/parse "2026-12-28T10:01:00.000900Z")
        end (java.time.Instant/parse "2026-12-28T10:01:00.000100Z")
        row (compute! engine [(incident #inst "2026-12-28T10:00:00Z")] [])]
    (is (= row (compute! engine [] [(probe start end)])))))

(deftest ^{:stratum 1} test-a-delayed-check-keeps-operator-action-in-the-window
  (let [engine (rel/create-engine nil {:dependency-health {:window-size 2}})
        early #inst "2026-12-28T10:00:00Z"
        start #inst "2026-12-28T10:01:00Z"
        late #inst "2026-12-28T10:02:00Z"
        action (assoc (incident early) :dependency/retryability :operator-action)
        initial (compute! engine [action (incident early) (incident late)] [])]
    (is (= 2 (:dependency/failure-count initial)))
    (is (= :degraded (:dependency/status initial)))
    (let [row (compute! engine [] [(probe start late)])]
      (is (= 2 (:dependency/failure-count row)))
      (is (= :operator-action-required (:dependency/status row)))
      (is (= late (:dependency/last-observed-at row))))))

(deftest ^{:stratum 1} test-clearing-a-new-failure-publishes-its-observation-time
  (let [stream (es/create-event-stream {:sinks []})
        engine (rel/create-engine stream)
        early #inst "2026-12-28T10:00:00Z"
        later #inst "2026-12-28T10:01:00Z"
        start #inst "2026-12-28T10:02:00Z"]
    (compute! engine [(incident early)] [])
    (let [row (compute! engine [(incident later)] [(probe start start)])
          event (last (es/get-events stream {:event-type :dependency/health-updated}))]
      (is (= later (:dependency/last-observed-at row)))
      (is (= :healthy (:dependency/status row)))
      (is (= row (select-keys event (keys row)))))))

(deftest ^{:stratum 1} test-publication-and-state-advance-are-serialized-per-engine
  (let [stream (es/create-event-stream {:sinks []})
        engine (rel/create-engine stream)
        early (incident #inst "2026-12-28T10:00:00Z")
        late (incident #inst "2026-12-28T10:02:00Z")
        nested (promise)
        publishing (promise)
        release (promise)
        entered (promise)]
    (es/subscribe! stream ::pause
                   (fn [event]
                     (when (and (= :dependency/health-updated (:event/type event))
                                (not (realized? publishing)))
                       (deliver publishing (Thread/holdsLock (:state engine)))
                       (deliver nested (compute! engine [late] []))
                       (deref release 5000 nil))))
    (let [first-run (future (compute! engine [early] []))]
      (is (true? (deref publishing 5000 nil)))
      (is (nil? (deref nested 5000 ::missing)))
      (let [second-run (future (deliver entered true) (compute! engine [late] []))]
        (is (true? (deref entered 5000 nil)))
        (is (= ::waiting (deref second-run 200 ::waiting)))
        (deliver release true)
        (is (= 1 (:dependency/failure-count (deref first-run 5000 nil))))
        (is (= 2 (:dependency/failure-count (deref second-run 5000 nil))))))
    (is (= 2 (:dependency/failure-count (compute! engine [] []))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-delayed-check-retains-just-the-later-outage
  (let [engine (rel/create-engine nil)
        early #inst "2026-12-28T10:00:00Z"
        start #inst "2026-12-28T10:01:00Z"
        late #inst "2026-12-28T10:02:00Z"
        incidents [(outage early) (outage early) (outage late)]
        checks [(probe start late)]
        together (compute! (rel/create-engine nil) incidents checks)]
    (is (= 1 (:dependency/failure-count together)))
    (is (= :unavailable (:dependency/status (compute! engine incidents []))))
    (is (= together (compute! engine [] checks)))
    (is (= together (compute! engine [(outage early)] [])))))

(deftest ^{:stratum 2} test-a-below-threshold-outage-is-still-an-observation
  (let [stream (es/create-event-stream {:sinks []})
        engine (rel/create-engine stream)
        early #inst "2026-12-28T10:00:00Z"
        start #inst "2026-12-28T10:01:00Z"
        late #inst "2026-12-28T10:02:00Z"]
    (compute! engine [(incident early)] [])
    (let [row (compute! engine [(outage late)] [(probe start late)])
          updates (es/get-events stream {:event-type :dependency/health-updated})]
      (is (= :healthy (:dependency/status row)))
      (is (= 1 (:dependency/failure-count row)))
      (is (= late (:dependency/last-observed-at row)))
      (is (= 2 (count updates)))
      (is (= row (select-keys (last updates) (keys row))))
      (is (empty? (es/get-events stream {:event-type :dependency/recovered}))))))

(comment ::dependency-batch-test)
