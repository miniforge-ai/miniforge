;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.conformance.core
  "Running a fixture's checks, one result each, and racing callers."
  (:require
   [ai.miniforge.resource-cleanup.interface :as resource-cleanup])
  (:import
   [java.util.concurrent CountDownLatch TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} result
  [id outcome detail]
  {:check/id id :check/outcome outcome :check/detail detail})

(defn- ^{:stratum 0} await-through-interrupts!
  "Wait for `latch` to open. An interrupt does not end the wait. It is set
   again after, so a caller cancelled before it was let go is interrupted
   at its own first blocking call."
  [^CountDownLatch latch]
  (loop [interrupted? false]
    (if (try (.await latch) true (catch InterruptedException _ false))
      (when interrupted? (.interrupt (Thread/currentThread)))
      (recur true))))

(defn- ^{:stratum 0} timed
  "Call `f`: its value, with the `System/nanoTime` reading of when it
   returned."
  [f]
  (let [value (f)] [value (System/nanoTime)]))

(defn- ^{:stratum 0} in-time
  "The value of `answer`, a caller's `[value returned-at]`, if it returned by
   `deadline`; nil if it returned later or not at all. A collector that runs
   late, descheduled say, so takes no answer given after the deadline."
  [deadline [value returned-at]]
  (when (and returned-at (<= returned-at deadline)) value))

(defn ^{:stratum 0} ms-left
  "Milliseconds from `now` to `deadline`, both `System/nanoTime` readings,
   rounded up so a wait that long does not end before the deadline; 0 once
   it has passed. The monotonic clock keeps a change to the wall clock from
   moving the deadline."
  [now deadline]
  (let [nanos (max 0 (- deadline now))
        ms (.toMillis TimeUnit/NANOSECONDS nanos)]
    (if (< (.toNanos TimeUnit/MILLISECONDS ms) nanos) (inc ms) ms)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} at-once
  [fs timeout-ms]
  (let [ready (CountDownLatch. (count fs))
        go (CountDownLatch. 1)
        calls (mapv #(future (.countDown ready) (await-through-interrupts! go) (timed %)) fs)]
    (try
      (.await ready)
      ;; The deadline is set before the gate opens, so no caller runs
      ;; before its time has started.
      (let [deadline (+ (System/nanoTime) (.toNanos TimeUnit/MILLISECONDS timeout-ms))]
        (.countDown go)
        (mapv #(in-time deadline (deref % (ms-left (System/nanoTime) deadline) nil)) calls))
      (finally
        (.countDown go)
        (run! future-cancel calls)))))

(defn- ^{:stratum 1} checked
  "Check `id`, run by `check`: its result. A broken `assert` or
   pre-condition throws an AssertionError, which is not an Exception. An
   interrupt or any other Error is thrown on, also out of what holds it:
   it is for the run, and says nothing of the check."
  [id check]
  (let [thrown (fn [failure]
                 (resource-cleanup/propagate-stop! failure)
                 (result id :check/failed {:thrown (.getName (class failure))}))]
    (try
      (let [found (check)]
        ;; A port can answer an interrupt with a value, and leave the thread's flag set.
        (resource-cleanup/propagate-interrupt!)
        (if-let [[passed? detail] found]
          (result id (if passed? :check/passed :check/failed) detail)
          (result id :check/unrun {})))
      (catch Exception e (thrown e))
      (catch AssertionError e (thrown e)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run
  [checks make-target]
  (mapv (fn [[id check]] (checked id #(check (make-target)))) checks))
