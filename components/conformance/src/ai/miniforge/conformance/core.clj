;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.conformance.core
  "Running a fixture's checks, one result each, and racing callers."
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

(defn- ^{:stratum 0} ms-until
  "Milliseconds from now to `deadline`, a `System/nanoTime` reading, or 0
   once it has passed. The monotonic clock keeps a change to the wall
   clock from moving the deadline."
  [deadline]
  (max 0 (.toMillis TimeUnit/NANOSECONDS (- deadline (System/nanoTime)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} at-once
  [fs timeout-ms]
  (let [ready (CountDownLatch. (count fs))
        go (CountDownLatch. 1)
        calls (mapv #(future (.countDown ready) (await-through-interrupts! go) (%)) fs)]
    (try
      (.await ready)
      (.countDown go)
      (let [deadline (+ (System/nanoTime) (.toNanos TimeUnit/MILLISECONDS timeout-ms))]
        (mapv #(deref % (ms-until deadline) nil) calls))
      (finally
        (.countDown go)
        (run! future-cancel calls)))))

(defn- ^{:stratum 1} checked
  "Check `id`, run by `check`: its result. A broken `assert` or
   pre-condition throws an AssertionError, which is not an Exception."
  [id check]
  (let [thrown #(result id :check/failed {:thrown (.getName (class %))})]
    (try
      (if-let [[passed? detail] (check)]
        (result id (if passed? :check/passed :check/failed) detail)
        (result id :check/unrun {}))
      (catch Exception e (thrown e))
      (catch AssertionError e (thrown e)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run
  [checks make-target]
  (mapv (fn [[id check]] (checked id #(check (make-target)))) checks))
