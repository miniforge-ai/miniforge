;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.event-stream.boundary.critical
  "Preserve fatal and interruption causes across storage and delivery boundaries."
  (:require [ai.miniforge.resource-cleanup.interface :as cleanup]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} cause cleanup/fatal-cause)

(def ^{:stratum 0} propagate! cleanup/propagate!)

(defn ^{:stratum 0} nonfatal?
  "Whether `thrown`, as a `try+` selector sees it, is what a plain
   `(catch Exception e)` takes: an Exception, or the value of an ex-info or
   a `throw+`, which slingshot unwraps. An Error, or any other Throwable
   that is not an Exception, is not."
  [thrown]
  (or (instance? Exception thrown) (not (instance? Throwable thrown))))

(defn ^{:stratum 0} restore-interrupt!
  "Set the thread's interrupt when `throwable` is an InterruptedException or
   has one among its causes. A blocking JDK call clears the flag when it
   throws one, so a caller that catches it and carries on would lose the
   interrupt. The causes do not say which thread was interrupted: one from
   another thread, such as the cause of a future's ExecutionException, sets
   this thread's flag too. Returns nil."
  [throwable]
  (when (cleanup/find-cause (partial instance? InterruptedException) throwable)
    (.interrupt (Thread/currentThread))))

(comment
  (cause nil)
  (nonfatal? {})
  (restore-interrupt! nil))
