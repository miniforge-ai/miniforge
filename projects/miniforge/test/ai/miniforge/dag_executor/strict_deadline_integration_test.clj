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
(ns ai.miniforge.dag-executor.strict-deadline-integration-test
  "A strict bound, the one worktree provisioning gives `run-runtime-timed`
   ({:timeout-ms n :strict? true}), ends the call at its deadline with real
   processes: no read wait past it after an early exit, and no SIGTERM
   grace for a child still running at it. A call without it allows up to
   1000 ms more for each."
  (:require [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as runtime]
            [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} bound-ms
  "The strict bound: long enough for the shell to start and record its pids."
  300)

(def ^{:stratum 0 :private true} held-pipe-script
  "Exit at once while a descendant, its pid recorded, holds stdout open."
  "printf '%s' \"$$\" > \"$1\"; sleep 5 & printf '%s' \"$!\" > \"$2\"; exit 0")

(def ^{:stratum 0 :private true} term-ignoring-script
  "Outlive the bound ignoring SIGTERM, with the shell's and its
   descendant's pids recorded."
  "trap '' TERM; printf '%s' \"$$\" > \"$1\"; sleep 5 & printf '%s' \"$!\" > \"$2\"; wait")

(defn- ^{:stratum 0} recorded-handle [pid-file]
  (when (fs/exists? pid-file)
    (.orElse (java.lang.ProcessHandle/of (parse-long (slurp (str pid-file)))) nil)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1 :private true} ceiling-ms
  "Past the bound by less than the 1000 ms a call without the strict bound
   adds, with room for scheduling."
  (+ bound-ms 600))

(defn- ^{:stratum 1} strict-call!
  "Run SCRIPT with /bin/sh under the strict bound, its pid files in
   DIRECTORY. Returns the reply, the elapsed ms, and whether the shell is
   alive after the call. Kills what the script left before returning."
  [directory script]
  (let [child-file (str (fs/path directory "child"))
        descendant-file (str (fs/path directory "descendant"))
        descriptor (runtime/make-descriptor {:executable "/bin/sh"})
        started (System/nanoTime)
        reply (oci/run-runtime-timed {:timeout-ms bound-ms :strict? true} descriptor
                                     "-c" script "strict-fixture" child-file descendant-file)
        elapsed-ms (quot (- (System/nanoTime) started) 1000000)
        child (recorded-handle child-file)
        child-alive? (boolean (some-> ^java.lang.ProcessHandle child .isAlive))]
    (run! (fn [^java.lang.ProcessHandle handle] (.destroyForcibly handle))
          (keep recorded-handle [child-file descendant-file]))
    {:reply reply :elapsed-ms elapsed-ms :child-alive? child-alive?}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-a-strict-call-stops-reading-at-its-deadline-after-an-early-exit
  (testing "given a child that exits at once while its descendant holds stdout →
            a timeout at the bound, not up to 1000 ms past the exit"
    (fs/with-temp-dir [directory {}]
      (let [{:keys [reply elapsed-ms]} (strict-call! directory held-pipe-script)]
        (is (= 124 (:exit reply)))
        (is (< elapsed-ms ceiling-ms) (str elapsed-ms " ms"))))))

(deftest ^{:stratum 2 :integration true} test-a-strict-call-kills-a-child-ignoring-sigterm-at-its-deadline
  (testing "given a child that ignores SIGTERM and outlives the bound → a timeout
            near the bound with the child gone, not 1000 ms of SIGTERM grace first"
    (fs/with-temp-dir [directory {}]
      (let [{:keys [reply elapsed-ms child-alive?]} (strict-call! directory term-ignoring-script)]
        (is (= 124 (:exit reply)))
        (is (< elapsed-ms ceiling-ms) (str elapsed-ms " ms"))
        (is (false? child-alive?))))))

(comment (clojure.test/run-tests 'ai.miniforge.dag-executor.strict-deadline-integration-test))
