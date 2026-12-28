;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.resource-cleanup.interrupt-cleanup-test
  (:require [ai.miniforge.resource-cleanup.interface :as cleanup]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} interruptible-release! [released]
  (.await (java.util.concurrent.CountDownLatch. 0))
  (reset! released true))

(defn- ^{:stratum 0} interrupt! []
  (.interrupt (Thread/currentThread)))

(defn- ^{:stratum 0} recording-flag [seen body!]
  (reset! seen (.isInterrupted (Thread/currentThread)))
  (body!))

(defn- ^{:stratum 0} thrown-by [f]
  (try+ (f) nil
        (catch Object _ (:throwable &throw-context))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} existing-interrupt-does-not-prevent-release
  (let [released (atom false)]
    (try+
      (.interrupt (Thread/currentThread))
      (cleanup/finish! (constantly nil) (partial interruptible-release! released))
      (let [flagged? (.isInterrupted (Thread/currentThread))]
        (is @released)
        (is flagged?))
      (finally (Thread/interrupted)))))

(deftest ^{:stratum 1} failure-cleanup-completes-before-restoring-interrupt
  (let [released (atom false)
        original (InterruptedException. "fixture original interruption")]
    (try+
      (.interrupt (Thread/currentThread))
      (let [caught (try+ (cleanup/after-failure! original (partial interruptible-release! released))
                         (catch Object _ (:throwable &throw-context)))
            flagged? (.isInterrupted (Thread/currentThread))]
        (is @released)
        (is (identical? original caught))
        (is flagged?))
      (finally (Thread/interrupted)))))

(defn- ^{:stratum 1} flag-seen-and-kept
  "Call `before!`, then run `body!` through holding-interrupt. Returns what
   was thrown, whether the flag was set inside, and whether it is set after;
   reading it last clears it."
  [before! body!]
  (let [seen (atom nil)]
    (before!)
    [(thrown-by (partial cleanup/holding-interrupt (partial recording-flag seen body!)))
     @seen
     (Thread/interrupted)]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} holding-interrupt-clears-a-pending-interrupt-and-sets-it-again
  (let [failure (ex-info "fixture failure" {})
        throw-failure! #(throw failure)]
    (is (= :done (cleanup/holding-interrupt (constantly :done))))
    (is (= [nil false true] (flag-seen-and-kept interrupt! (constantly :done)))
        "f runs with the flag clear, and the flag is set again when f returns")
    (is (= [failure false true] (flag-seen-and-kept interrupt! throw-failure!))
        "the flag is set again when f throws")
    (is (= [nil false false] (flag-seen-and-kept (constantly nil) (constantly :done)))
        "with no interrupt pending, the flag stays clear")
    (is (= [nil false true] (flag-seen-and-kept (constantly nil) interrupt!))
        "an interrupt that arrives while f runs is left set")))

(comment ::interrupt-safe-resource-release)
