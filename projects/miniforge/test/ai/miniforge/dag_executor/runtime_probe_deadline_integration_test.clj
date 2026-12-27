;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.dag-executor.runtime-probe-deadline-integration-test
  "A runtime probe that hangs is killed at a governed run's deadline, not
   after its own 5 s (N11 §2.2). Here, not in the dag-executor component:
   it starts a real process and waits for the deadline."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as runtime-process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.io File]
   [java.util.concurrent CountDownLatch TimeUnit]
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} alive?
  "True while process PID runs, polling up to 2 s for it to end."
  [pid]
  (let [until (+ (System/currentTimeMillis) 2000)]
    (loop []
      (let [live (.orElse (.map (java.lang.ProcessHandle/of pid)
                                (reify java.util.function.Function
                                  (apply [_ h] (.isAlive ^java.lang.ProcessHandle h))))
                          false)]
        (if (and live (< (System/currentTimeMillis) until))
          (do (Thread/sleep 20) (recur))
          live)))))

(defn- ^{:stratum 0} probe-hung-runtime
  "Probe a runtime whose `info` runs PRELUDE, then sleeps 30 s, with a
   deadline OFF-MS off. With SLOW-SETUP?, the probe's stream readers
   start only once the deadline has passed. Returns
   [result ms-taken probe-pid ms-past-the-deadline]."
  ([prelude] (probe-hung-runtime prelude 300 false))
  ([prelude off-ms slow-setup?]
   (let [dir    (.toFile (Files/createTempDirectory "hung-runtime" (make-array FileAttribute 0)))
         pidf   (File. dir "pid")
         script (File. dir "runtime")
         reader runtime-process/read-stream-future]
     (try
       (spit script (str "#!/bin/sh\n" prelude "echo $$ > '" pidf "'\nexec sleep 30\n"))
       (.setExecutable script true)
       (let [d        (descriptor/make-descriptor {:runtime-kind :docker :executable (str script)})
             started  (System/currentTimeMillis)
             deadline (+ started off-ms)
             slow     (fn [stream]
                        (.await (CountDownLatch. 1) (max 0 (- deadline (System/currentTimeMillis))) TimeUnit/MILLISECONDS)
                        (reader stream))
             result   (with-redefs [runtime-process/read-stream-future (if slow-setup? slow reader)]
                        (descriptor/runtime-info d deadline))
             ended    (System/currentTimeMillis)]
         [result (- ended started) (parse-long (str/trim (slurp pidf))) (- ended deadline)])
       (finally
         (run! #(.delete ^File %) (reverse (file-seq dir))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-hung-probe-is-killed-at-the-deadline
  (testing "given a runtime whose `info` hangs → it is reported unavailable
            by the deadline, and its process is gone"
    (let [[result took pid] (probe-hung-runtime "")]
      (is (false? (:available? result)))
      (is (< took 2000) "ended by the deadline, not the probe's own 5 s")
      (is (not (alive? pid)))))
  (testing "given one that ignores SIGTERM → it is killed at the deadline,
            not after the usual 1 s grace"
    (let [[result took pid] (probe-hung-runtime "trap '' TERM\n")]
      (is (false? (:available? result)))
      (is (< took 1000) "300 ms to the deadline, then SIGKILL with no grace")
      (is (not (alive? pid)))))
  (testing "given setup that lasts until the deadline, for a probe that
            ignores SIGTERM → it is killed at once, not after its timeout"
    (let [[result _ pid past] (probe-hung-runtime "trap '' TERM\n" 1000 true)]
      (is (false? (:available? result)))
      (is (< past 500) "ms past the deadline: the old wait was the whole 1 s timeout")
      (is (not (alive? pid))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.runtime-probe-deadline-integration-test))
