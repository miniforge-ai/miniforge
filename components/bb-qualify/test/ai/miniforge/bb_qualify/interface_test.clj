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
(ns ai.miniforge.bb-qualify.interface-test
  "bb qualify launches a registered gate with the repeat command as its
   arguments and git's repository bindings removed, and refuses anything
   else with exit 2."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.bb-proc.interface :as proc]
            [ai.miniforge.bb-qualify.interface :as qualify]
            [ai.miniforge.bb-test-runner.interface :as test-runner]
            [clojure.java.io :as io])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

;; Fixtures
(def ^{:stratum 0} ^:private registry
  {:fixture/gate {:ns 'ai.miniforge.fixture.gate :aliases [:dev :test]}
   :fixture/taking {:ns 'ai.miniforge.fixture.taking :aliases [:dev] :args ["target-file"]}
   :fixture/bad  {:ns "not-a-symbol" :aliases []}
   :fixture/taking-badly {:ns 'ai.miniforge.fixture.gate :aliases [:dev] :args [:target-file]}})

(def ^{:stratum 0} ^:private env
  {"GIT_DIR" "/elsewhere/.git" "GIT_INDEX_FILE" "/elsewhere/index" "PATH" "/usr/bin" "GIT_SSH_COMMAND" "ssh"})

(deftest ^{:stratum 0} test-unlaunchable-gate-exits-2
  (testing "given a gate the registry file lacks → exit 2, nothing launched"
    (let [dir  (str (Files/createTempDirectory "bb-qualify" (make-array FileAttribute 0)))
          path (str (io/file dir "gates.edn"))]
      (spit path "{}")
      (is (= 2 (qualify/run! path dir ["fixture/gate"]))))))

;------------------------------------------------------------------------------ Layer 1

;; Tests
(deftest ^{:stratum 1} test-registered-gate-launches-its-main
  (testing "given a registered gate, with or without a leading colon → its -main with the repeat command, git bindings removed"
    (doseq [arg ["fixture/gate" ":fixture/gate"]]
      (let [{:keys [argv] :as plan} (qualify/launch-plan registry [arg] env)]
        (is (= ["clojure" "-M:dev:test" "-m" "ai.miniforge.fixture.gate" "bb" "qualify" "fixture/gate"] argv))
        (is (= {"PATH" "/usr/bin" "GIT_SSH_COMMAND" "ssh"} (:env plan)))))))

(deftest ^{:stratum 1} test-a-gate-gets-the-arguments-it-names
  (testing "given a gate that takes an argument → its -main gets it after the gate id; without it → usage that names it"
    (is (= ["bb" "qualify" "fixture/taking" "my target.edn"]
           (drop 4 (:argv (qualify/launch-plan registry ["fixture/taking" "my target.edn"] env)))))
    (is (= "Usage: bb qualify fixture/taking <target-file>"
           (:anomaly/message (qualify/launch-plan registry ["fixture/taking"] env))))))

(deftest ^{:stratum 1} test-run-launches-from-root-and-returns-child-exit
  (testing "given a registered gate → one launch of its argv from the root, with the sanitized env and inherited streams; the child's exit code, zero or not, is returned"
    (let [dir  (str (Files/createTempDirectory "bb-qualify" (make-array FileAttribute 0)))
          path (str (io/file dir "gates.edn"))]
      (spit path (pr-str registry))
      (doseq [code [0 3]]
        (let [calls (atom [])]
          (with-redefs [proc/sh (fn [opts & argv] (swap! calls conj [opts (vec argv)]) {:exit code})]
            (is (= code (qualify/run! path dir ["fixture/gate"]))))
          (let [[[opts argv] & more] @calls]
            (is (nil? more))
            (is (= ["clojure" "-M:dev:test" "-m" "ai.miniforge.fixture.gate" "bb" "qualify" "fixture/gate"] argv))
            (is (= dir (:dir opts)))
            (is (= (test-runner/sanitize-git-worktree-env (into {} (System/getenv))) (:env opts)))
            (is (= [:inherit :inherit :inherit] ((juxt :in :out :err) opts)))))))))

(deftest ^{:stratum 1} test-anything-else-is-refused
  (testing "given no gate, two gates, an unqualified id, an unknown gate, a malformed entry, or too few or many arguments → an anomaly naming the known gates where useful"
    (doseq [[args type] [[[] :invalid-input] [["fixture/gate" "fixture/gate"] :invalid-input]
                         [["gate"] :invalid-input] [["fixture/other"] :not-found] [["fixture/bad"] :invalid-input]
                         [["fixture/taking-badly" "a.edn"] :invalid-input]
                         [["fixture/taking"] :invalid-input] [["fixture/taking" "a.edn" "b.edn"] :invalid-input]]]
      (let [plan (qualify/launch-plan registry args env)]
        (is (anomaly/anomaly? plan))
        (is (= type (:anomaly/type plan)))))
    (is (re-find #"fixture/bad, fixture/gate" (:anomaly/message (qualify/launch-plan registry ["fixture/other"] env))))))
