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
(ns ai.miniforge.cli.main.commands.etl-run-test
  "What `etl run` hands the JVM entry point it shells out to."
  (:require
   [ai.miniforge.cli.main :as main]
   [ai.miniforge.cli.main.commands.etl :as etl]
   [ai.miniforge.cli.main.commands.etl.paths :as etl-paths]
   [ai.miniforge.cli.main.commands.etl.shell :as etl-shell]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [babashka.cli :as cli]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private run-id
  "A run id, as it is typed after --recover."
  "0b5a1c1e-0000-4000-8000-000000000001")

(def ^{:stratum 0} ^:private runs-directory
  "A directory, as it is typed after --runs-dir."
  "kept-runs")

(def ^{:stratum 0} ^:private pack-arguments
  "What every `etl run` of these tests gives the JVM command first."
  ["run" "pipeline.edn" "--env" "env.edn"])

(def ^{:stratum 0} ^:private typed-pack
  "A pack as it is typed on the command line, which is not the one that
   `handed-on` runs when the command line names none."
  "elsewhere/pipeline.edn")

(def ^{:stratum 0} ^:private partial-exit
  "What the JVM command exits with after a run that left records out: a
   status that is neither success nor plain failure."
  3)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} handed-on
  "The arguments `etl run` with `opts` gives the JVM command, and the status
   it exits with when that command exits with `partial-exit`."
  [opts]
  (let [given (atom nil)]
    (with-redefs [etl-paths/resolve-pack-paths vector
                  etl-shell/shell-etl!         (fn [args] (reset! given args) partial-exit)
                  shared/exit!                 identity]
      (let [status (etl/etl-run-cmd (merge {:pack "pipeline.edn" :env "env.edn"} opts))]
        [@given status]))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-recover-reaches-the-jvm-command
  (testing "--recover with a run id → passed on, and the JVM command's own exit status comes back"
    (is (= [["run" "pipeline.edn" "--env" "env.edn" "--recover" run-id] partial-exit]
           (handed-on {:recover run-id}))))
  (testing "no --recover → no such argument"
    (is (= [["run" "pipeline.edn" "--env" "env.edn"] partial-exit] (handed-on {})))))

(deftest ^{:stratum 2} test-recover-is-read-as-typed
  (testing "text that reads as data → handed on as text, for the JVM command to refuse"
    (let [entry (first (filter (comp #{["etl" "run"]} :cmds) main/dispatch-table))]
      (doseq [typed ["false" "nil" "12"]]
        (is (= ["--recover" typed]
               (take-last 2 (first (handed-on (cli/parse-opts ["--recover" typed] entry))))))))))

(deftest ^{:stratum 2} test-the-options-of-an-unfinished-run-reach-the-jvm-command
  (let [entry (first (filter (comp #{["etl" "run"]} :cmds) main/dispatch-table))]
    (doseq [typed [["--resume"]
                   ["--replace"]
                   ["--runs-dir" runs-directory]
                   ["--runs-dir" "false"]
                   ["--resume" "--runs-dir" runs-directory]]]
      (testing (str "given " typed " → passed on as typed")
        (is (= (into pack-arguments typed) (first (handed-on (cli/parse-opts typed entry)))))))
    (doseq [flag ["--resume" "--replace"]]
      (testing (str "given " flag " before the pack → the pack is still the pack")
        (is (= ["run" typed-pack "--env" "env.edn" flag]
               (first (handed-on (cli/parse-opts [flag typed-pack] entry)))))))))

(comment
  (handed-on {:recover "id"}))
