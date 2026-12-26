;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.dag-executor.protocols.impl.runtime.process-shutdown
  "Defer cancellation until the owned process tree has received forced termination."
  (:require [ai.miniforge.dag-executor.protocols.impl.runtime.deadline :as deadline]
            [slingshot.slingshot :refer [try+]])
  (:import [java.lang ProcessHandle]
           [java.util.concurrent TimeUnit TimeoutException]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} targets [^Process child]
  (with-open [descendants (.descendants (.toHandle child))]
    (conj (vec (reverse (iterator-seq (.iterator descendants)))) (.toHandle child))))

(defn- ^{:stratum 0} signal! [force? handles]
  (doseq [^ProcessHandle handle handles :when (.isAlive handle)]
    (if force? (.destroyForcibly handle) (.destroy handle))))

(defn- ^{:stratum 0} wait-once!
  "Wait until UNTIL for PROCESS, the direct child's Process or a
   descendant's ProcessHandle, to exit."
  [process until]
  (if (instance? Process process)
    (.waitFor ^Process process (deadline/remaining-ns until) TimeUnit/NANOSECONDS)
    (try+
      (.get (.onExit ^ProcessHandle process) (deadline/remaining-ns until) TimeUnit/NANOSECONDS)
      (catch TimeoutException _ false))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} await-exit!
  "Wait for each of PROCESSES in turn, all against the one deadline UNTIL.
   An interrupt is recorded in INTERRUPTED and the wait goes on."
  [processes until interrupted]
  (doseq [process processes]
    (loop []
      (when-not (deadline/expired? until)
        (let [outcome (try+ (wait-once! process until)
                           (catch InterruptedException _ ::interrupted))]
          (when (= ::interrupted outcome)
            (vreset! interrupted true)
            (recur)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} stop!
  "Terminate the snapshotted descendants and direct child, leaf first. Graceful
   and forced waits each have a fixed deadline; interrupts never reset either.
   GRACE-MS is the wait after SIGTERM, and FORCED-MS, GRACE-MS when not
   given, the wait after SIGKILL. AWAITED is what each wait waits for:
   :child, the default, the direct child alone; :tree, every snapshotted
   descendant too, so a descendant still removing its lock files after
   the child exits keeps the rest of GRACE-MS before SIGKILL."
  ([child grace-ms] (stop! child grace-ms grace-ms :child))
  ([child grace-ms forced-ms awaited]
   (let [handles (targets child)
         awaits (if (= :tree awaited) (cons child (butlast handles)) [child])
         graceful-until (deadline/after-ms grace-ms)
         forced-until (+ graceful-until (* forced-ms deadline/nanos-per-ms))
         interrupted (volatile! (Thread/interrupted))]
     (try+
       (signal! false handles)
       (await-exit! awaits graceful-until interrupted)
       (signal! true handles)
       (await-exit! awaits forced-until interrupted)
       (finally (when @interrupted (.interrupt (Thread/currentThread))))))))

(comment
  (let [child (.start (ProcessBuilder. ["java" "-version"]))
        grace-ms (.toMillis (java.time.Duration/ofSeconds 1))]
    (stop! child grace-ms)))
