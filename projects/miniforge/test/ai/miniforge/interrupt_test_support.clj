;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.interrupt-test-support
  "Helpers for this project's tests of work done on an interrupted thread."
  (:require [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} interrupt! []
  (.interrupt (Thread/currentThread)))

(defn ^{:stratum 0} outcome-and-flag
  "Call `before!`, then `f`. Returns [what `f` returned or threw, whether the
   thread was interrupted after it]. Reading the flag clears it, so call this
   before any assertion: clojure.test can consume a pending flag."
  [before! f]
  (before!)
  (let [outcome (try+ (f) (catch Object _ (:throwable &throw-context)))]
    [outcome (Thread/interrupted)]))

(comment ::interrupted-thread-tests)
