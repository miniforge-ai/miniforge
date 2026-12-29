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
(ns ai.miniforge.gate.timeouts-config-load-integration-test
  "The gates read their deadlines from timeouts.edn when timeouts-config
   loads: a new value reaches the command that key bounds, and a missing
   key or a bad value stops the load. Project tests: they reload a
   namespace, which takes longer than a brick test may."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.gate.git-change :as git-change]
   [ai.miniforge.gate.git-fixtures :refer [exited host-ctx]]
   [ai.miniforge.gate.timeouts-config :as sut]
   [ai.miniforge.subprocess.interface :as subprocess]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private distinct-timeouts
  "A timeouts.edn with a different value per key, none of them shipped, so
   the tests see which key each command's deadline was read from."
  {:gate/capsule-read-timeout-ms 11 :gate/git-timeout-ms 777 :gate/cleanup-timeout-ms 888})

(defn- ^{:stratum 0} reload!
  "Reload timeouts-config, with `config/load-config-resource` returning
   TIMEOUTS when they are given."
  ([] (require 'ai.miniforge.gate.timeouts-config :reload))
  ([timeouts]
   (with-redefs [config/load-config-resource (constantly timeouts)]
     (reload!))))

(defn- ^{:stratum 0} deadlines-used
  "{:read ms :cleanup ms}: the `:timeout-ms` a read through `git-change/run`
   and a cleanup through `git-change/cleanup!` each get, with
   `subprocess/run-bounded` stubbed."
  []
  (let [seen (atom [])]
    (with-redefs [subprocess/run-bounded (fn [_argv opts] (swap! seen conj (:timeout-ms opts)) (exited 0 ""))]
      (git-change/run host-ctx ["git" "status"])
      (git-change/cleanup! host-ctx ["rm" "-rf" "--" "/export"]))
    (zipmap [:read :cleanup] @seen)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-each-command-gets-its-own-keys-deadline
  (testing "given timeouts.edn with a different value per key → each is loaded, and a read and a cleanup each get their key's"
    (try
      (reload! distinct-timeouts)
      (is (= distinct-timeouts sut/timeouts))
      (is (= {:read 777 :cleanup 888} (deadlines-used)))
      (finally (reload!))))
  (testing "given the shipped file again → its values, and the commands get them"
    (let [shipped (config/load-config-resource sut/config-path)]
      (is (= shipped sut/timeouts))
      (is (= {:read (:gate/git-timeout-ms shipped) :cleanup (:gate/cleanup-timeout-ms shipped)} (deadlines-used))))))

(deftest ^{:stratum 1} test-a-missing-key-or-a-bad-deadline-stops-the-load
  (testing "given a key left out, or a deadline of 0 → loading the namespace throws"
    (try
      (doseq [k (keys distinct-timeouts)]
        (is (thrown? Exception (reload! (dissoc distinct-timeouts k))) (str "without " k))
        (is (thrown? Exception (reload! (assoc distinct-timeouts k 0))) (str k " at 0")))
      (finally (reload!))))
  (testing "given the shipped file again → the namespace holds its values"
    (is (= (config/load-config-resource sut/config-path) sut/timeouts))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
