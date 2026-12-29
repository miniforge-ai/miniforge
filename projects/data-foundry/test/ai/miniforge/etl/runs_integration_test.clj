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

(def ^{:stratum 0} ^:private other-code
  "A code pin that is not this process's."
  (delay "the pin of other code"))

(def ^{:stratum 0} ^:private no-code
  "The code pin of a process that has no source on its classpath."
  (delay nil))

(def ^{:stratum 0} ^:private store-text
  "The text of an anomaly of the store, which is not for a person to read."
  "the store's own text")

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

(deftest ^{:stratum 2} test-resume-begins-a-run-when-none-is-unfinished
  (testing "given :resume and no run of the plan → a new run, not a resumed one"
    (let [owning (own (admitted archive) {:runs/unfinished :resume})]
      (is (schema/succeeded? owning) (pr-str (:error owning)))
      (is (not (contains? owning :run/resumed-stages)))
      (run-store/release-run! (:owned owning)))))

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

(use-fixtures :each fx/in-temp-dir)
