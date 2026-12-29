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
(ns ai.miniforge.etl.main-options-test
  "How the JVM command reads the options of `run`."
  (:require
   [ai.miniforge.etl.main :as main]
   [ai.miniforge.etl.report :as report]
   [ai.miniforge.etl.runner :as runner]
   [ai.miniforge.schema.interface :as schema]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private run-id
  "A run id, as it is typed after --recover."
  "0b5a1c1e-0000-4000-8000-000000000001")

(def ^{:stratum 0} ^:private pipeline
  "The path of a pipeline's file."
  "pipeline.edn")

(def ^{:stratum 0} ^:private runs-directory
  "A directory, as it is typed after --runs-dir."
  "kept-runs")

(def ^{:stratum 0} ^:private new-run
  "The context of a run that no option describes."
  {:outcomes/recover nil
   :runs/unfinished  nil
   :runs/directory   nil})

(defn- ^{:stratum 0} note-run!
  "Stands in for `run-pack`: put the pipeline's path and the run's `context`
   in `given`, and run nothing."
  [given pipeline _env context]
  (reset! given [pipeline context])
  (schema/failure :pipeline-run "not run"))

(defn- ^{:stratum 0} note-exit!
  "Stands in for `exit!`: put `exit-code` in `code`, and leave the command."
  [code exit-code]
  (reset! code exit-code)
  (throw (ex-info "exit" {})))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private pack
  "The arguments of `run` that name a pack: its pipeline and environment."
  [pipeline "--env" "env.edn"])

(defn- ^{:stratum 1} run-args
  "What `run` with `args` hands the runner, as [pipeline context], or :none
   when it does not get that far, and its exit code."
  [& args]
  (let [given (atom :none)
        code  (atom nil)]
    (with-redefs [runner/run-pack (partial note-run! given)
                  main/exit!      (partial note-exit! code)]
      (with-out-str
        (try
          (apply main/-main "run" args)
          (catch clojure.lang.ExceptionInfo _))))
    [@given @code]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-flag-does-not-take-the-pipelines-path
  (doseq [[flag unfinished] [["--resume" :resume] ["--replace" :replace]]]
    (testing (str "given " flag " before the pipeline's path → the path is still the pipeline")
      (is (= [[pipeline (assoc new-run :runs/unfinished unfinished)] report/failed-exit-code]
             (apply run-args flag pack))))))

(deftest ^{:stratum 2} test-recover-is-read-as-typed
  (testing "text that reads as data → handed on as text, so the runner refuses it and no new run starts"
    (doseq [typed ["false" "nil" "12" run-id]]
      (is (= [[pipeline (assoc new-run :outcomes/recover typed)] report/failed-exit-code]
             (apply run-args (concat pack ["--recover" typed]))))))
  (testing "no id after --recover → refused before the runner is called"
    (is (= [:none report/failed-exit-code] (apply run-args (concat pack ["--recover"])))))
  (testing "no option → a new run, kept beside the pipeline"
    (is (= [[pipeline new-run] report/failed-exit-code] (apply run-args pack)))))

(deftest ^{:stratum 2} test-the-options-of-an-unfinished-run-are-handed-on
  (doseq [[options described] [[["--resume"] {:runs/unfinished :resume}]
                               [["--replace"] {:runs/unfinished :replace}]
                               [["--runs-dir" runs-directory] {:runs/directory runs-directory}]
                               [["--runs-dir" "false"] {:runs/directory "false"}]
                               [["--resume" "--recover" run-id] {:runs/unfinished :resume :outcomes/recover run-id}]]]
    (testing (str "given " options " → the run's context says so")
      (is (= [[pipeline (merge new-run described)] report/failed-exit-code]
             (apply run-args (concat pack options))))))
  (doseq [options [["--resume" "--replace"] ["--runs-dir"]]]
    (testing (str "given " options " → refused before the runner is called")
      (is (= [:none report/failed-exit-code] (apply run-args (concat pack options)))))))

(comment
  (apply run-args (concat pack ["--recover" "false"])))
