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
(ns ai.miniforge.etl.runs-integration-test
  "Owning a pack's run in a run store on disk: beginning it, going on with
   it after its process died, giving it up, and recording its end. Each test
   writes to a directory of its own, so the tests are in this project."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.etl.code-pin :as code-pin]
   [ai.miniforge.etl.messages :as msg]
   [ai.miniforge.etl.recover-fixtures :as fx]
   [ai.miniforge.etl.runs :as runs]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [ai.miniforge.pipeline-run-store.interface :as run-store]
   [ai.miniforge.pipeline-runner.interface :as pr-run]
   [ai.miniforge.schema.interface :as schema]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private request-key
  "The key that every plan of these tests is admitted under."
  "runs-test")

(def ^{:stratum 0} ^:private archive
  "The file that the plan's archive stage writes to."
  "archive.edn")

(def ^{:stratum 0} ^:private other-archive
  "Another file for the archive stage, which makes another plan."
  "elsewhere.edn")

(def ^{:stratum 0} ^:private runs-directory
  "The directory, beside the pipeline's file, that keeps its runs."
  ".runs")

(def ^{:stratum 0} ^:private run-error
  "The error of a run that failed."
  "a stage failed")

(def ^{:stratum 0} ^:private earlier-run
  "The id of an earlier run that a run goes on from."
  #uuid "5f0c1c3e-8a52-4a64-9f3a-0d6f1b7e2c11")

(def ^{:stratum 0} ^:private another-run
  "The id of another earlier run."
  #uuid "9d2b7a10-3c44-4f0e-8e6b-4a1c5d9e7f22")

(def ^{:stratum 0} ^:private no-run-id
  "Text that is not the id of a run."
  "not-a-run-id")

(def ^{:stratum 0} ^:private other-code
  "A code pin that is not this process's."
  (delay "the pin of other code"))

(def ^{:stratum 0} ^:private no-code
  "The code pin of a process that has no source on its classpath."
  (delay nil))

(def ^{:stratum 0} ^:private store-text
  "The text of an anomaly of the store, which is not for a person to read."
  "the store's own text")

(def ^{:stratum 0} ^:private completed
  "The result of a pipeline run that completed."
  (schema/success :pipeline-run {:pipeline-run/status :completed}))

(defn- ^{:stratum 0} keep-all [records _config] records)

(defn- ^{:stratum 0} keep-none [_records _config] [])

(def ^{:stratum 0} ^:private made-by-another
  "A function that another function made, which no later process knows."
  (constantly []))

(defn- ^{:stratum 0} own [plan context]
  (runs/own! (str (io/file fx/*dir* "pipeline.edn")) plan context))

(defn- ^{:stratum 0} reason [failure]
  (get-in failure [:anomaly :anomaly/data :refusal/reason]))

(defn- ^{:stratum 0} execution-id [owning]
  (:run/execution-id (run-store/current-state (:owned owning))))

(defn- ^{:stratum 0} end-stages!
  "Start an attempt at each of the first `n` stages of `plan` in `owned`, and
   end it as succeeded."
  [owned plan n]
  (doseq [{:stage/keys [id]} (take n (:plan/stages plan))]
    (let [start   {:repeatable? true :at (Instant/now)}
          started (run-store/update-run! owned #(run-store/start-attempt % id start))
          attempt (run-store/running-attempt started id)]
      (run-store/end-attempt! owned attempt {:result {:status :completed} :outcome :succeeded :at (Instant/now)}))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private nothing-ran
  "The result of a run that failed before a stage of its process ran."
  (schema/failure :pipeline-run run-error))

(defn- ^{:stratum 1} status-in-store
  "The status that the store has for the run of `plan` beside the pipeline."
  [plan]
  (:run/status (run-store/run-state (run-store/open-store (io/file fx/*dir* runs-directory)) (:plan/run-id plan))))

(defn- ^{:stratum 1} admitted
  "The fixtures' pipeline as an admitted plan, its archive stage writing to
   the file `archive`. Another file gives another plan under the same key."
  [archive]
  (let [environment (fx/env fx/*dir* archive)]
    (plan/admit {:request/key request-key :request/pipeline fx/pipeline :request/environment environment} nil)))

(defn- ^{:stratum 1} died-after
  "Begin a run of `plan` with `context` in a process that dies once the
   first `ended` stages have ended. Returns the id of its execution."
  [plan context ended]
  (let [owning (own plan context)
        id     (execution-id owning)]
    (end-stages! (:owned owning) plan ended)
    (run-store/release-run! (:owned owning))
    id))

(defn- ^{:stratum 1} owned-after
  "Own a run of `plan` with `context`, and end its first `ended` stages."
  [plan context ended]
  (let [owned (:owned (own plan context))]
    (end-stages! owned plan ended)
    owned))

(deftest ^{:stratum 1} test-a-refusal-the-base-has-no-words-for-names-its-reason
  (testing "given something that is not an admitted plan → refused, with the store's reason in the error"
    (let [refused (own nil {})]
      (is (= :store/not-a-plan (reason refused)))
      (is (= (msg/t :run/store-refused {:reason :store/not-a-plan}) (:error refused)))))
  (testing "given an anomaly that has no reason → its type is in the error, and its own text is not"
    (let [failure (#'runs/refusal-failure (anomaly/anomaly :unavailable store-text {}))]
      (is (= (msg/t :run/store-refused {:reason :unavailable}) (:error failure)))
      (is (str/includes? (:error failure) (str :unavailable)))
      (is (= store-text (get-in failure [:anomaly :anomaly/message]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-one-process-at-a-time-owns-a-run
  (let [plan   (admitted archive)
        first  (own plan {})
        second (own plan {:runs/unfinished :replace})]
    (testing "given no run of the plan → the process owns a new one, kept beside the pipeline"
      (is (schema/succeeded? first) (pr-str (:error first)))
      (is (not (contains? first :run/resumed-stages)))
      (is (= :running (status-in-store plan))))
    (testing "given a process that owns the run → another is refused, whatever it asks for"
      (is (schema/failed? second))
      (is (= [:store/run-owned (msg/t :run/owned)] [(reason second) (:error second)])))
    (run-store/release-run! (:owned first))))

(deftest ^{:stratum 2} test-an-unfinished-run-is-refused-resumed-or-replaced
  (let [plan     (admitted archive)
        died     (died-after plan {} 1)
        refused  (own plan {})
        resumed  (own plan {:runs/unfinished :resume})
        same?    (= died (execution-id resumed))
        _        (run-store/release-run! (:owned resumed))
        replaced (own plan {:runs/unfinished :replace})]
    (testing "given a run whose process died → a run that asks for neither is refused and told the run's id"
      (is (= [:store/run-unfinished (msg/t :run/unfinished {:run died})] [(reason refused) (:error refused)]))
      (is (str/includes? (:error refused) (str died))))
    (testing "given :resume → the process goes on with that execution, and says how many stages had ended"
      (is (schema/succeeded? resumed) (pr-str (:error resumed)))
      (is (= [true 1] [same? (:run/resumed-stages resumed)])))
    (testing "given :replace → the process begins another execution"
      (is (schema/succeeded? replaced) (pr-str (:error replaced)))
      (is (not= died (execution-id replaced)))
      (is (not (contains? replaced :run/resumed-stages))))
    (run-store/release-run! (:owned replaced))))

(deftest ^{:stratum 2} test-resume-is-refused-when-no-run-is-unfinished
  (let [plan    (admitted archive)
        unknown (own plan {:runs/unfinished :resume})
        begun   (status-in-store plan)
        owned   (owned-after plan {} 3)
        _       (runs/end! owned completed)
        _       (run-store/release-run! owned)
        ended   (own plan {:runs/unfinished :resume})]
    (testing "given :resume and no run of the plan → refused, with nothing to go on with, and no run is begun"
      (is (= [:store/run-unknown (msg/t :run/nothing-unfinished)] [(reason unknown) (:error unknown)]))
      (is (nil? begun)))
    (testing "given :resume and a run that has ended → refused in the same words, and the run stays ended"
      (is (= [:state/run-ended (msg/t :run/nothing-unfinished)] [(reason ended) (:error ended)]))
      (is (= :completed (status-in-store plan))))))

(deftest ^{:stratum 2} test-resume-goes-on-with-a-run-that-started-no-stage
  (let [plan    (admitted archive)
        died    (died-after plan {} 0)
        resumed (own plan {:runs/unfinished :resume})]
    (testing "given :resume and a run whose process died before any stage → the same execution, with no stage ended"
      (is (schema/succeeded? resumed) (pr-str (:error resumed)))
      (is (= [died 0] [(execution-id resumed) (:run/resumed-stages resumed)])))
    (run-store/release-run! (:owned resumed))))

(deftest ^{:stratum 2} test-only-what-began-a-run-resumes-it
  (let [plan     (admitted archive)
        resume   {:runs/unfinished :resume}
        died     (died-after plan {} 1)
        changed  (with-redefs [code-pin/loaded other-code] (own plan resume))
        unpinned (with-redefs [code-pin/loaded no-code] (own plan resume))
        replan   (own (admitted other-archive) resume)
        resumed  (own plan resume)]
    (testing "given other code → refused, and told which run to give up"
      (is (= [:store/implementation-changed (msg/t :run/code-changed {:run died})] [(reason changed) (:error changed)]))
      (is (str/includes? (:error changed) (str died))))
    (testing "given a process that has no pin of its code → refused"
      (is (= [false (msg/t :run/code-unpinned)] [(schema/succeeded? unpinned) (:error unpinned)])))
    (testing "given another environment under the same key → refused as another plan, and told which run to give up"
      (is (= [:store/plan-changed (msg/t :run/plan-changed {:run died})] [(reason replan) (:error replan)]))
      (is (str/includes? (:error replan) (str died))))
    (testing "given the code and the plan that began it → resumed"
      (is (schema/succeeded? resumed) (pr-str (:error resumed)))
      (is (= died (execution-id resumed))))
    (run-store/release-run! (:owned resumed))))

(deftest ^{:stratum 2} test-only-the-functions-that-began-a-run-resume-it
  (let [plan    (admitted archive)
        began   {:transforms (assoc pr-run/built-in-transforms :keep keep-all)}
        unnamed {:transforms {:keep made-by-another}}
        _       (died-after plan began 1)
        other   (own plan {:runs/unfinished :resume :transforms {:keep keep-none}})
        resumed (own plan (assoc began :runs/unfinished :resume))
        _       (run-store/release-run! (:owned resumed))
        _       (died-after plan (assoc unnamed :runs/unfinished :replace) 1)
        again   (own plan (assoc unnamed :runs/unfinished :resume))]
    (testing "given another function under the same keyword → refused"
      (is (= :store/implementation-changed (reason other))))
    (testing "given the functions that began the run, the runner's built-in ones among them → resumed"
      (is (schema/succeeded? resumed) (pr-str (:error resumed))))
    (testing "given a run begun with a function that another function made → refused, even with that function"
      (is (= :store/implementation-changed (reason again))))))

(deftest ^{:stratum 2} test-a-process-without-a-pin-resumes-no-run
  (with-redefs [code-pin/loaded no-code]
    (let [plan     (admitted archive)
          died     (died-after plan {} 1)
          resumed  (own plan {:runs/unfinished :resume})
          replaced (own plan {:runs/unfinished :replace})]
      (testing "given a run that a process without a pin began → not resumed, even by another such process"
        (is (= [false (msg/t :run/code-unpinned)] [(schema/succeeded? resumed) (:error resumed)])))
      (testing "given that refusal → nothing owns the run, and it can be replaced"
        (is (schema/succeeded? replaced) (pr-str (:error replaced)))
        (is (not= died (execution-id replaced))))
      (run-store/release-run! (:owned replaced)))))

(deftest ^{:stratum 2} test-a-run-keeps-the-earlier-run-it-goes-on-from
  (let [plan    (admitted archive)
        resume  {:runs/unfinished :resume}
        _       (died-after plan {:outcomes/recover earlier-run} 1)
        other   (own plan (assoc resume :outcomes/recover another-run))
        resumed (own plan resume)
        kept    (runs/recovers (:owned resumed))
        _       (run-store/release-run! (:owned resumed))
        named   (own plan (assoc resume :outcomes/recover (str/upper-case (str earlier-run))))]
    (testing "given a resume that names another earlier run → refused: the run is not the one that was begun"
      (is (= :store/implementation-changed (reason other))))
    (testing "given a resume that names none → the run goes on from the one it was begun with"
      (is (= (str earlier-run) kept)))
    (testing "given a resume that names the same run, spelled in capitals → resumed"
      (is (schema/succeeded? named) (pr-str (:error named)))
      (is (= (str earlier-run) (runs/recovers (:owned named)))))
    (run-store/release-run! (:owned named))))

(deftest ^{:stratum 2} test-a-run-that-goes-on-from-none-names-none
  (testing "given a run begun without an earlier run → it recovers none"
    (let [owned (owned-after (admitted archive) {} 0)]
      (is (nil? (runs/recovers owned)))
      (run-store/release-run! owned))))

(deftest ^{:stratum 2} test-an-earlier-run-named-by-other-text-is-pinned-as-written
  (testing "given an earlier run named by text that is no UUID → pinned as written, for that run's reader to refuse"
    (let [owned (owned-after (admitted archive) {:outcomes/recover no-run-id} 0)]
      (is (= no-run-id (runs/recovers owned)))
      (run-store/release-run! owned))))

(deftest ^{:stratum 2} test-runs-are-kept-where-the-caller-says
  (testing "given :runs/directory → the run is kept there, and nothing beside the pipeline"
    (let [elsewhere (io/file fx/*dir* "elsewhere")
          owned     (owned-after (admitted archive) {:runs/directory (str elsewhere)} 0)]
      (is (.isDirectory elsewhere))
      (is (not (.exists (io/file fx/*dir* runs-directory))))
      (run-store/release-run! owned)))
  (testing "given a :runs/directory that is nil → beside the pipeline, as without one"
    (let [plan  (admitted archive)
          owned (owned-after plan {:runs/directory nil} 0)]
      (is (= :running (status-in-store plan)))
      (run-store/release-run! owned))))

(deftest ^{:stratum 2} test-the-end-of-a-run-is-recorded
  (testing "given a run whose stages all ended → the store has it ended, and the next run is a new one"
    (let [plan     (admitted archive)
          owned    (owned-after plan {} 3)
          ended    (runs/end! owned completed)
          status   (status-in-store plan)
          _        (run-store/release-run! owned)
          next-run (own plan {})]
      (is (= [completed :completed] [ended status]))
      (is (schema/succeeded? next-run) (pr-str (:error next-run)))
      (run-store/release-run! (:owned next-run)))))

(deftest ^{:stratum 2} test-a-run-that-is-not-over-is-left-as-it-is
  (let [plan        (admitted archive)
        owned       (owned-after plan {} 3)
        unfinished  (assoc completed :run/unfinished? true)]
    (testing "given a result without a run, of a run whose stages started → marked unfinished, and the run still running"
      (is (= [(assoc nothing-ran :run/unfinished? true) :running] [(runs/end! owned nothing-ran) (status-in-store plan)])))
    (testing "given a result marked unfinished → the result as it was, and the run still running"
      (is (= [unfinished :running] [(runs/end! owned unfinished) (status-in-store plan)])))
    (run-store/release-run! owned)))

(deftest ^{:stratum 2} test-a-result-without-a-run-is-marked-when-the-next-run-would-wait
  (let [plan      (admitted archive)
        unstarted (owned-after plan {} 0)
        unmarked  (runs/end! unstarted nothing-ran)
        _         (run-store/release-run! unstarted)
        next-run  (own plan {})
        _         (end-stages! (:owned next-run) plan 1)
        marked    (runs/end! (:owned next-run) nothing-ran)
        _         (run-store/release-run! (:owned next-run))
        refused   (own plan {})]
    (testing "given a run that started no stage → the result as it was, and the next run begins"
      (is (= [nothing-ran true] [unmarked (schema/succeeded? next-run)])))
    (testing "given a run with a stage that started → marked unfinished, and the store refuses the next run"
      (is (= [true :store/run-unfinished] [(:run/unfinished? marked) (reason refused)])))))

(deftest ^{:stratum 2} test-an-end-that-cannot-be-recorded-fails-the-run
  (let [plan         (admitted archive)
        owned        (owned-after plan {} 1)
        failed       (assoc (schema/failure :pipeline-run run-error) :pipeline-run (:pipeline-run completed))
        unrecorded   (runs/end! owned completed)
        marked-over  (runs/end! owned (assoc completed :run/unfinished? false))
        both         (runs/end! owned failed)
        not-recorded (msg/t :run/end-not-recorded)
        both-errors  (msg/t :run/failed-end-not-recorded {:error run-error})]
    (testing "given a run with a stage that has not ended → a failure marked unfinished that keeps the run"
      (is (= [false true (:pipeline-run completed)] ((juxt schema/succeeded? :run/unfinished? :pipeline-run) unrecorded)))
      (is (= [not-recorded :state/run-unfinished] [(:error unrecorded) (reason unrecorded)]))
      (is (= :running (status-in-store plan))))
    (testing "given a result that says the run is over → marked unfinished all the same"
      (is (true? (:run/unfinished? marked-over))))
    (testing "given a run that had failed → its own error stays in the message, and the anomaly is the store's refusal"
      (is (= [both-errors :state/run-unfinished] [(:error both) (reason both)]))
      (is (str/includes? (:error both) run-error)))
    (run-store/release-run! owned)))

(use-fixtures :each fx/in-temp-dir)
