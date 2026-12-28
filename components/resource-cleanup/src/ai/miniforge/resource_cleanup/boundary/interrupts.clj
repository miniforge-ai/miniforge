;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.resource-cleanup.boundary.interrupts
  "The two forms of an interrupt: what a call throws, and the thread's flag,
   which stays set when a call answers with a value instead.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} channel-interrupts
  "What an interrupted file operation throws, by name: Babashka has neither class."
  #{"java.nio.channels.ClosedByInterruptException" "java.nio.channels.FileLockInterruptionException"})

(defn ^{:stratum 0} propagate-interrupt! []
  (when (.isInterrupted (Thread/currentThread))
    (throw (InterruptedException.))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} interrupt? [failure]
  (or (instance? InterruptedException failure)
      (contains? channel-interrupts (.getName (class failure)))))

(comment (interrupt? (InterruptedException.)))
