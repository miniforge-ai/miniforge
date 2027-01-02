;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.resource-cleanup.interface
  "API surface class 1: internal Clojure exception policy at owned-resource
   boundaries. Scoped propagation is local to the calling thread, never part
   of a serialized EDN result or a wire protocol."
  (:require [ai.miniforge.resource-cleanup.boundary.critical :as critical]
            [ai.miniforge.resource-cleanup.boundary.critical-scope :as scope]
            [ai.miniforge.resource-cleanup.boundary.operations :as operations]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} on-failure!
  "Call operation with no arguments. Return its value unchanged.
   If it throws, pass the original Throwable to handle! without traversing causes.
   The handler owns classification and propagation. Args: [operation handle!]."
  critical/on-failure!)

(def ^{:stratum 0} find-cause
  "Find the first cause satisfying predicate; tolerate cycles and nil. Args: [predicate throwable]."
  critical/find-cause)

(def ^{:stratum 0} fatal-cause
  "Find Error or InterruptedException in a cause chain; tolerate cycles and nil."
  critical/cause)

(def ^{:stratum 0} propagate!
  "Rethrow the original Throwable, restoring the thread flag for interruption."
  critical/propagate!)

(def ^{:stratum 0} propagate-critical!
  "Propagate the first Error in a cause chain or, failing that, its first interruption."
  critical/propagate-critical!)

(def ^{:stratum 0} preserving-critical
  "For a synchronous operation, opt into propagation at participating anomaly boundaries.
   No change to callers outside the binding. Args: [operation]."
  scope/preserving)

(def ^{:stratum 0} propagate-if-requested!
  "Before returning an anomaly, honor preserving-critical. Re-throw the original Error
   in preference to interruption, otherwise restore and throw the interruption. Args: [throwable]."
  scope/propagate-if-requested!)

(def ^{:stratum 0} holding-interrupt
  "Call f with the thread's pending interrupt cleared, and set the flag again
   when f returns or throws if it was set on entry. The flag is never cleared
   on exit, so an interrupt that arrives while f runs stays set unless f
   itself clears it. Returns what f returns. Args: [f]."
  operations/holding-interrupt)

(def ^{:stratum 0} after-failure!
  "Attempt cleanup after a captured Throwable, then propagate with fatal priority.
   Preserve structured wrappers and retain independent failures as suppressed.
   Clear an existing interrupt during cleanup, restoring it afterward."
  operations/after-failure!)

(def ^{:stratum 0} finish!
  "Run operation then cleanup even if the operation throws. Ignore return values;
   return nil on success, otherwise propagate with fatal priority and no cycles.
   These are throwing effect ports; returned anomaly values are not exceptions.
   Cleanup runs with a pre-existing interrupt temporarily cleared and restored."
  operations/finish!)

(comment ::owned-resource-failure-policy)
