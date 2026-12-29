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
(ns ai.miniforge.etl.durable-run-integration-test
  "A pack whose run is not over when its process ends, and the process that
   goes on with the run or gives it up: each test runs the pack of
   `recover-fixtures` more than once, through `runner/run-pack` or the `run`
   command, on local files."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.etl.cursors :as cursors]
   [ai.miniforge.etl.main :as main]
   [ai.miniforge.etl.messages :as msg]
   [ai.miniforge.etl.recover-fixtures :as fx]
   [ai.miniforge.etl.report :as report]
   [ai.miniforge.etl.runner :as runner]
   [ai.miniforge.pipeline-run-store.interface :as run-store]
   [ai.miniforge.schema.interface :as schema]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private main-file
  "The file that the pack's main stage writes to, as `fx/env` names it."
  "main.edn")

(def ^{:stratum 0} ^:private archive
  "The file that the pack's archive stage writes to."
  "archive.edn")

(def ^{:stratum 0} ^:private stage-count
  "How many stages the pack has."
  (count (:pipeline/stages fx/pipeline)))

(def ^{:stratum 0} ^:private store-failure
  "What the run store answers when it cannot write."
  (anomaly/anomaly :unavailable "the disk is full" {}))

(def ^{:stratum 0} ^:private resume
  "The context of a run that goes on with an unfinished one."
  {:runs/unfinished :resume})

(def ^{:stratum 0} ^:private replace-run
  "The context of a run that gives an unfinished one up."
  {:runs/unfinished :replace})

(def ^{:stratum 0} ^:private runs-directory
  "A directory for the pack's runs that is not the one beside its pipeline."
  "kept-runs")

(def ^{:stratum 0} ^:private pack-files
  "The pack's pipeline and environment files, as `fx/run-pack!` names them."
  ["pipeline.edn" "env.edn"])

(def ^{:stratum 0} ^:private cancelled
  "The context of a run that is cancelled before its first stage."
  {:cancelled? (constantly true)})

(defn- ^{:stratum 0} dies [& _]
  (throw (Error.)))

(defn- ^{:stratum 0} in-dir [file-name]
  (io/file fx/*dir* file-name))

(defn- ^{:stratum 0} reason [failure]
  (get-in failure [:anomaly :anomaly/data :refusal/reason]))

(defn- ^{:stratum 0} status [result]
  (get-in result [:pipeline-run :pipeline-run/status]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-with [context]
  (fx/run-pack! fx/*dir* archive context))

(defn- ^{:stratum 1} written
  "What the files of the two publish stages hold now, nil for one that is
   gone."
  []
  (mapv (partial fx/read-edn fx/*dir*) [main-file archive]))

(defn- ^{:stratum 1} unpublish!
  "Delete what the publish stages wrote, so that a stage that runs again
   shows."
  []
  (run! (comp io/delete-file in-dir) [main-file archive]))

(defn- ^{:stratum 1} die-while-keeping!
  "Run the pack with `context` in a process that dies once every stage has
   ended, before the run's cursors are written."
  [context]
  (with-redefs [cursors/persist-cursors! dies]
    (is (thrown? Error (fx/run-pack! fx/*dir* archive context)))))

(defn- ^{:stratum 1} run-command
  "The lines that the `run` command prints for the pack in `fx/*dir*` with
   `options`, and the status it exits with."
  [& options]
  (let [code           (atom nil)
        [pipeline env] (map (comp str in-dir) pack-files)
        run            (partial apply main/-main "run" pipeline "--env" env options)
        printed        (with-redefs [main/exit! (partial reset! code)] (with-out-str (run)))]
    [(str/split-lines printed) @code]))

(def ^{:stratum 1} ^:private resumed-line
  "The summary's line of a run that found every stage of the pack ended."
  (msg/t :run/resumed {:value stage-count}))

(deftest ^{:stratum 1} test-a-run-that-ended-does-not-stop-the-next
  (doseq [[label archive-file context ending] [["completed" archive {} :completed]
                                               ["failed at a sink that would not open" nil {} :failed]
                                               ["was cancelled" archive cancelled :cancelled]]]
    (testing (str "given a run that " label " → its end is recorded, and a plain run after it is not refused")
      (let [ended    (fx/run-pack! fx/*dir* archive-file context)
            next-run (fx/run-pack! fx/*dir* archive-file context)]
        (is (= [ending nil] [(status ended) (:run/unfinished? ended)]))
        (is (= [ending nil] [(status next-run) (reason next-run)]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-run-whose-process-died-is-refused-until-it-is-resumed
  (let [_        (die-while-keeping! {})
        _        (unpublish!)
        refused  (run-with {})
        resumed  (run-with resume)
        rewrote  (written)
        next-run (run-with resume)]
    (testing "given a run whose process died → a plain run is refused, told the run's id, and runs no stage"
      (is (= :store/run-unfinished (reason refused)))
      (is (= (msg/t :run/unfinished {:run (fx/run-id-of resumed)}) (:error refused)))
      (is (nil? (:pipeline-run refused))))
    (testing "given :resume → the run ends, with what it leaves on disk, and no stage runs again"
      (is (schema/succeeded? resumed) (pr-str (:error resumed)))
      (is (= stage-count (:run/resumed-stages resumed)))
      (is (= [nil nil] rewrote))
      (is (.exists (io/file (:outcomes/path resumed))))
      (is (.exists (io/file fx/*dir* ".cursors" "pipeline.edn"))))
    (testing "given a run that has ended → the next run is a new one, though it asks to resume"
      (is (schema/succeeded? next-run) (pr-str (:error next-run)))
      (is (not (contains? next-run :run/resumed-stages)))
      (is (not= (fx/run-id-of resumed) (fx/run-id-of next-run))))))

(deftest ^{:stratum 2} test-a-run-that-is-given-up-runs-every-stage-again
  (testing "given a run whose process died, and :replace → another run, which runs every stage"
    (let [_        (die-while-keeping! {})
          _        (unpublish!)
          replaced (run-with replace-run)]
      (is (schema/succeeded? replaced) (pr-str (:error replaced)))
      (is (not (contains? replaced :run/resumed-stages)))
      (is (= [fx/records fx/records] (written))))))

(deftest ^{:stratum 2} test-a-run-whose-watermark-was-not-written-is-resumed
  (let [blocked (in-dir ".cursors")
        _       (spit blocked "a file where a directory belongs")
        unkept  (run-with {})
        _       (io/delete-file blocked)
        resumed (run-with resume)]
    (testing "given cursors that cannot be written → the run fails, and is marked as not over"
      (is (= [false true] [(schema/succeeded? unkept) (:run/unfinished? unkept)])))
    (testing "given the same run resumed once they can → it ends, and its watermark is written"
      (is (schema/succeeded? resumed) (pr-str (:error resumed)))
      (is (= (fx/run-id-of unkept) (fx/run-id-of resumed)))
      (is (.isDirectory blocked)))))

(deftest ^{:stratum 2} test-a-run-its-journal-cannot-follow-leaves-nothing-and-is-resumed
  (let [halted  (with-redefs [run-store/end-attempt! (constantly store-failure)] (run-with {}))
        left    [(:outcomes/path halted) (.exists (in-dir ".cursors"))]
        resumed (run-with resume)]
    (testing "given a store that cannot record a stage's end → the run is not over, and leaves no outcomes or cursors"
      (is (= [false true store-failure] ((juxt schema/succeeded? :run/unfinished? :journal/anomaly) halted)))
      (is (= [nil false] left)))
    (testing "given the same run resumed → it ends"
      (is (schema/succeeded? resumed) (pr-str (:error resumed)))
      (is (= (fx/run-id-of halted) (fx/run-id-of resumed))))))

(deftest ^{:stratum 2} test-a-resumed-recovery-goes-on-from-its-earlier-run
  (testing "given a recovery whose process died, resumed without naming the earlier run → it still goes on from that run"
    (let [failed  (fx/run-pack! fx/*dir* nil {})
          _       (die-while-keeping! {:outcomes/recover (fx/run-id-of failed)})
          resumed (run-with resume)]
      (is (schema/succeeded? resumed) (pr-str (:error resumed)))
      (is (= (fx/run-id-of failed) (get-in resumed [:pipeline-run :pipeline-run/recovers])))
      (is (= [fx/records fx/records] (written))))))

(deftest ^{:stratum 2} test-a-resumed-recovery-whose-earlier-run-is-gone-runs-no-stage
  (testing "given a recovery whose process died, and the earlier run's outcomes gone since → it fails for that reason, and runs no stage"
    (let [earlier (fx/run-id-of (fx/run-pack! fx/*dir* nil {}))
          _       (die-while-keeping! {:outcomes/recover earlier})
          file    (fx/outcomes-file fx/*dir* earlier)
          _       (io/delete-file file)
          _       (unpublish!)
          resumed (run-with resume)]
      (is (= (msg/t :run/recover-not-found {:run earlier :path (str file)}) (:error resumed)))
      (is (nil? (:pipeline-run resumed)))
      (is (= [nil nil] (written))))))

(deftest ^{:stratum 2} test-a-pack-and-an-environment-name-one-run
  (let [_         (die-while-keeping! {})
        pipeline  (str (io/file fx/*dir* "." "pipeline.edn"))
        other     (fx/write-edn! (in-dir "other.edn") (fx/env fx/*dir* archive))
        respelt   (runner/run-pack pipeline (str (in-dir "env.edn")) {})
        elsewhere (runner/run-pack pipeline other {})]
    (testing "given the pack's path written another way → the same run, which is still unfinished"
      (is (= :store/run-unfinished (reason respelt))))
    (testing "given the same pipeline with another environment file → another run, which the unfinished one does not stop"
      (is (not= :store/run-unfinished (reason elsewhere)))
      (is (some? (status elsewhere))))))

(deftest ^{:stratum 2} test-the-command-goes-on-with-a-run-whose-process-died
  (let [_                (die-while-keeping! {})
        _                (unpublish!)
        [refused failed] (run-command)
        unwritten        (written)
        [resumed ended]  (run-command "--resume")]
    (testing "given a run whose process died, and no option → the command fails and runs no stage"
      (is (= report/failed-exit-code failed))
      (is (some #{(msg/t :run/failed)} refused))
      (is (= [nil nil] unwritten)))
    (testing "given --resume → the run ends, no stage runs again, and the summary counts the stages found ended"
      (is (= report/successful-exit-code ended) (pr-str resumed))
      (is (some #{resumed-line} resumed))
      (is (= [nil nil] (written))))))

(deftest ^{:stratum 2} test-the-command-gives-up-a-run-whose-process-died
  (testing "given a run whose process died, and --replace → another run, which runs every stage and is not said to be resumed"
    (let [_             (die-while-keeping! {})
          _             (unpublish!)
          [lines ended] (run-command "--replace")]
      (is (= report/successful-exit-code ended) (pr-str lines))
      (is (not-any? #{resumed-line} lines))
      (is (every? some? (written))))))

(deftest ^{:stratum 2} test-the-command-keeps-runs-where-it-is-told
  (testing "given --runs-dir → the run is kept in that directory, which was not there before"
    (let [elsewhere     (in-dir runs-directory)
          _             (run-with {})
          before        (.exists elsewhere)
          [lines ended] (run-command "--runs-dir" (str elsewhere))]
      (is (= [false report/successful-exit-code] [before ended]) (pr-str lines))
      (is (seq (.list elsewhere))))))

(use-fixtures :each fx/in-temp-dir)
