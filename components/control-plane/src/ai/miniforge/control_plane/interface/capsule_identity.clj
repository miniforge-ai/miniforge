;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.interface.capsule-identity
  "Class 1: trusted controller operations. Identity evidence is not action authority."
  (:require [ai.miniforge.control-plane.boundary.capsule-job-reader :as reader]
            [ai.miniforge.control-plane.capsule-exit :as exit]
            [ai.miniforge.control-plane.capsule-identity :as capsule]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} reserve
  "Before acquisition, assign a fresh UUID. The host allocates a monotonic
   generation and retains the resulting reservation outside the capsule."
  capsule/reserve)

(def ^{:stratum 0} issue
  "Seal only a trusted, freshly acquired executor receipt and independent
   provider reads. Never import a stored environment or sign the Job handle."
  capsule/issue)

(def ^{:stratum 0} matches?
  "Use protected host state and fresh provider reads before every action.
   Verify containment authority, fences and provider preconditions separately."
  capsule/matches?)

(def ^{:stratum 0} observe-pod-exit
  "Use fresh native observations and the protected current host binding.
   Confirms only container exits in the exact signed Pod. Not proof that
   the Job has no other Pods or that containment is complete."
  exit/observe)

(def ^{:stratum 0} observe-job-exit
  "Trusted host only: independently retain all Pod UIDs in :retained-pod-uids.
   Read :job-before, one fresh unfiltered namespace :pod-list (first and
   only page), then :job. Supply the current cluster and namespace as for
   observe-pod-exit. Reports observed exits, not containment or authority."
  exit/observe-job)

(def ^{:stratum 0} read-job-exit!
  "Use only a protected capsule binding, never a request. Its bounded
   zero-argument ports share a deadline. :current! includes independently
   retained Pod UIDs. :observe! reads fresh placement, Job and Pod.
   :list-pods! reads the entire pinned namespace without selectors,
   cache or pagination. No provider handles are returned."
  reader/read-exit!)

(comment ::a-job-name-is-not-a-capsule-identity)
