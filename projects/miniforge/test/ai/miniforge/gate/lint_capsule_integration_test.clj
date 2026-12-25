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
(ns ai.miniforge.gate.lint-capsule-integration-test
  "A linter run through each container adapter: what the linter itself did
   is told from what the runtime CLI did instead. Stand-in `docker` and
   `kubectl` CLIs run the capsule's command on the host's `sh`."
  (:require [ai.miniforge.dag-executor.environment-deadline-integration-test :as env-test]
            [ai.miniforge.dag-executor.protocols.executor :as proto]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes :as kubernetes]
            [ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline :as env-deadline]
            [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
            [ai.miniforge.gate.lint.command :as sut]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} timeout-ms
  "A deadline no linter here reaches."
  30000)

(defn ^{:stratum 0} container-executor
  "An executor over the OCI runtime CLI at the path CLI."
  [cli]
  (oci-cli/create-oci-cli-executor {:runtime-kind :podman :executable (str cli)}))

(defn ^{:stratum 0} pod-executor
  "An executor over the kubectl at the path CLI."
  [cli]
  (kubernetes/create-kubernetes-executor {:kubectl-path (str cli) :namespace "ns"}))

(defn ^{:stratum 0} refusing-cli!
  "A runtime CLI in DIR that finds the pod and then runs nothing, exiting 1
   as one does for a container that is gone."
  [dir]
  (env-test/executable! (io/file dir "refusing")
                        (str "#!/bin/sh\n"
                             "if [ \"$1\" = get ]; then echo p; exit 0; fi\n"
                             "echo 'Error: no such container' >&2; exit 1\n")))

(def ^{:stratum 0 :private true} stall-timeout-ms
  "A deadline that passes while a runtime CLI stalls. Long enough for a
   linter that only prints to end before it on a busy host."
  5000)

(def ^{:stratum 0 :private true} endless-output
  "A linter that writes until it is stopped."
  ["sh" "-c" "yes finding"])

(defn ^{:stratum 0} ending-cli!
  "CLI, a runtime's, wrapped by one in DIR that does THEN, shell source,
   after each command it ran."
  [dir cli then]
  (env-test/executable! (io/file dir "ending")
                        (str "#!/bin/sh\n"
                             "'" cli "' \"$@\"; s=$?\n"
                             "case \" $* \" in *' exec '*) " then ";; esac\n"
                             "exit $s\n")))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} lint-through
  "The outcome of COMMAND, a linter's, run through EXECUTOR."
  ([executor command] (lint-through executor command timeout-ms))
  ([executor command deadline-ms]
   (sut/run-linter {:execution/execute-fn     proto/execute!
                    :execution/executor       executor
                    :execution/environment-id "c"}
                   {:id :x :command command :timeout-ms deadline-ms :max-runs 1}
                   ["a.clj"])))

(def ^{:stratum 1 :private true} adapters
  "[name executor-over working-cli!] of each container adapter."
  [["a container" container-executor env-test/runtime-running-on-host]
   ["a pod" pod-executor #(env-test/kubectl-with-lookup % "echo p; exit 0")]])

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-linter-that-ran-keeps-its-own-exit-test
  (doseq [[where executor-over working-cli!] adapters
          code [1 127]]
    (testing (str "given a linter in " where " that exits " code " → its findings, with that code")
      (let [run (lint-through (executor-over (working-cli! (env-test/temp-dir)))
                              ["sh" "-c" (str "echo 'a.clj:1:1: bad'; exit " code)])]
        (is (= [:exited code] ((juxt :outcome :exit) run)) (pr-str run))
        (is (= "a.clj:1:1: bad\n" (:out run)))))))

(deftest ^{:stratum 2} a-runtime-that-fails-after-the-linter-does-not-fail-it-test
  (doseq [[where executor-over working-cli!] adapters]
    (testing (str "given a linter in " where " that passes, then a lost connection → its own exit 0")
      (let [dir (env-test/temp-dir)
            run (lint-through (executor-over (ending-cli! dir (working-cli! dir) "exit 1")) ["true"])]
        (is (= [:exited 0] ((juxt :outcome :exit) run)) (pr-str run))))))

(deftest ^{:stratum 2} a-runtime-that-stalls-after-the-linter-keeps-its-findings-test
  (let [lint-then-stall
        (fn [[where executor-over working-cli!]]
          (let [dir (env-test/temp-dir)
                cli (ending-cli! dir (working-cli! dir) "sleep 60")]
            [where (lint-through (executor-over cli)
                                 ["sh" "-c" "echo 'a.clj:1:1: bad'; exit 1"]
                                 stall-timeout-ms)]))]
    ;; Both at once, and without the host's grace: each takes its whole deadline.
    (doseq [[where run] (with-redefs [env-deadline/host-grace-ms 0]
                          (doall (pmap lint-then-stall adapters)))]
      (testing (str "given a linter in " where " that ends, then a stalled runtime CLI → its findings")
        (is (= [:exited 1 "a.clj:1:1: bad\n"] ((juxt :outcome :exit :out) run)) (pr-str run))))))

(deftest ^{:stratum 2} only-output-past-the-limit-overflows-test
  (doseq [[where executor-over working-cli!] adapters
          :let [dir (env-test/temp-dir)
                cli (working-cli! dir)]
          [given expected cli command]
          [["a linter that writes without end" :overflowed cli endless-output]
           ["a runtime CLI that exits with that code itself" :not-started
            (ending-cli! dir cli "exit 141") ["miniforge-no-such-linter"]]]]
    (testing (str "given " given " in " where " → " expected)
      (is (= expected (:outcome (lint-through (executor-over cli) command)))))))

(deftest ^{:stratum 2} a-linter-that-never-ran-is-not-a-finding-test
  (doseq [[where executor-over working-cli!] adapters
          :let [dir (env-test/temp-dir)]
          [given cli command reason]
          [["the linter is not installed" (working-cli! dir) "miniforge-no-such-linter" "miniforge-no-such-linter"]
           ["the runtime refuses the call" (refusing-cli! dir) "true" "no such container"]
           ["the runtime CLI cannot start" (io/file dir "absent-cli") "true" ""]]]
    (testing (str "given " where " where " given " → not started")
      (let [run (lint-through (executor-over cli) [command])]
        (is (= :not-started (:outcome run)) (pr-str run))
        (is (str/includes? (:err run) reason))))))

(deftest ^{:stratum 2} an-interrupted-linter-is-not-a-finding-test
  (doseq [[where executor-over working-cli!] adapters]
    (testing (str "given an interrupt while a linter runs in " where " → interrupted")
      (let [executor (executor-over (working-cli! (env-test/temp-dir)))
            run      (try
                       (.interrupt (Thread/currentThread))
                       (lint-through executor ["sleep" "60"])
                       (finally (Thread/interrupted)))]
        (is (= :interrupted (:outcome run)) (pr-str run))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.gate.lint-capsule-integration-test))
