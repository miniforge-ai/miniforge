;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.event-stream.interrupt-delivery-test
  "A sink or subscriber that throws an InterruptedException, directly or as a
   cause, leaves the publishing thread interrupted; any other failure does not."
  (:require [ai.miniforge.event-stream.interface :as events]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} throwing [thrown & _args]
  (throw thrown))

(defn- ^{:stratum 0} flag-after-publish
  "Publish an event to `stream` on a thread not interrupted; whether the
   thread is interrupted afterwards. The flag is cleared before returning, even
   when publishing throws, so it never reaches later tests."
  [stream]
  (Thread/interrupted)
  (try (events/publish! stream {:event/type :workflow/started :message "fixture event"})
       (Thread/interrupted)
       (finally (Thread/interrupted))))

(defn- ^{:stratum 0} wrapped-interrupt []
  (ex-info "delivery gave up" {} (InterruptedException.)))

(defn- ^{:stratum 0} sink-stream
  "A stream whose one sink is `sink`."
  [sink]
  (events/create-event-stream {:sinks [sink]}))

(defn- ^{:stratum 0} subscribed-stream
  "A stream with no sinks and one subscriber, `callback`."
  [callback]
  (doto (events/create-event-stream {:sinks []})
    (events/subscribe! :fixture-subscriber callback)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} an-interrupted-delivery-sets-the-interrupt
  (testing "a sink"
    (is (true? (flag-after-publish (sink-stream (partial throwing (InterruptedException.)))))))
  (testing "a sink that wraps the InterruptedException"
    (is (true? (flag-after-publish (sink-stream (partial throwing (wrapped-interrupt)))))))
  (testing "a subscriber"
    (is (true? (flag-after-publish (subscribed-stream (partial throwing (InterruptedException.)))))))
  (testing "a subscriber that wraps the InterruptedException"
    (is (true? (flag-after-publish (subscribed-stream (partial throwing (wrapped-interrupt))))))))

(deftest ^{:stratum 1} another-failed-delivery-leaves-the-flag-clear
  (is (false? (flag-after-publish (sink-stream (partial throwing (ex-info "disk full" {}))))))
  (is (false? (flag-after-publish (subscribed-stream (partial throwing (ex-info "subscriber failed" {})))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.event-stream.interrupt-delivery-test))
