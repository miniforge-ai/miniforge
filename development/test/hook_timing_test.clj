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
(ns hook-timing-test
  "Run the actual task hooks against harmless pre-commit dependencies."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fixture [last-task]
  (let [tasks (:tasks (edn/read-string (slurp "bb.edn")))
        callbacks (select-keys tasks [:enter :leave])
        hook {:depends '[first-stage second-stage] :task '(println "done")}
        stubs {:requires '([hook-timing])
               'first-stage '(println "one")
               'second-stage last-task
               'pre-commit hook}
        graph (merge callbacks stubs)]
    {:paths ["tasks"] :tasks graph}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} invoke [flag task last-task]
  (fs/with-temp-dir [dir {}]
    (let [config (fs/path dir "bb.edn")]
      (fs/create-dir (fs/path dir "tasks"))
      (fs/copy "tasks/hook_timing.clj" (fs/path dir "tasks" "hook_timing.clj"))
      (spit (str config) (pr-str (fixture last-task)))
      (p/sh {:extra-env {"MINIFORGE_HOOK_TIMINGS" flag}}
            "bb" "--config" (str config) task "private-canary"))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} times-only-the-requested-hook
  (let [{:keys [exit out err]} (invoke "1" "pre-commit" '(println "two"))]
    (is (zero? exit) err)
    (is (= ["one" "two" "done"] (str/split-lines out)))
    (is (re-find #"(?s)start first-stage.*finish first-stage \d+ ms.*start second-stage.*finish second-stage \d+ ms" err))
    (is (not (str/includes? err "private-canary"))))
  (doseq [[flag task] [["0" "pre-commit"] ["1" "first-stage"]]]
    (let [{:keys [exit err]} (invoke flag task '(println "two"))]
      (is (zero? exit) err)
      (is (empty? err)))))

(deftest ^{:stratum 2} preserves-failing-stage
  (let [{:keys [exit err]} (invoke "1" "pre-commit" '(System/exit 37))]
    (is (= 37 exit))
    (is (re-find #"start second-stage" err))
    (is (not (re-find #"finish second-stage" err)))))

(comment
  (fixture (quote (println "two"))))
