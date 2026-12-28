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
(ns ai.miniforge.etl.qualification.admitted-plan-runs
  "Runs the admitted-plan gate's pipeline three ways: through
   `execute-pipeline`, through the recording backend over a local one, and
   in a fresh JVM that gets only the plan's JSON. Each run is recorded with
   `admitted-plan-summary/summary`."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.etl.qualification.admitted-plan-fixtures :as fx]
   [ai.miniforge.etl.qualification.admitted-plan-registry :as registry]
   [ai.miniforge.etl.qualification.admitted-plan-summary :as summary]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [ai.miniforge.pipeline-runner.interface :as pr-run]
   [ai.miniforge.subprocess.interface :as subprocess]
   [clojure.edn :as edn]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} run-timeout-ms
  "A run still going after this has hung; the pipeline does no real I/O."
  10000)

(def ^{:stratum 0} ^:private fresh-jvm-timeout-ms
  "Long enough to load the runner in a new JVM on a busy machine."
  180000)

(def ^{:stratum 0} ^:private fresh-jvm-grace-ms 2000)

(def ^{:stratum 0} ^:private worker-namespace
  "Named, not required: the worker requires this namespace."
  "ai.miniforge.etl.qualification.admitted-plan-worker")

(defn ^{:stratum 0} run-through-local-api
  "Bind `admitted` and run it with `execute-pipeline`, publishing in `dir`."
  [admitted dir]
  (let [calls  (atom [])
        {:keys [bind connectors context]} (registry/worker calls dir)
        result (pr-run/execute-pipeline (:pipeline (bind admitted)) connectors context)]
    (summary/summary result @calls dir)))

(defn- ^{:stratum 0} run-threads
  "The live threads of run `run-id`. The local backend names each one
   pipeline-run-<id>."
  [run-id]
  (let [thread-name (str "pipeline-run-" run-id)]
    (filterv #(= thread-name (.getName ^Thread %))
             (keys (Thread/getAllStackTraces)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} bind-once-released
  "What `bind` gives for `admitted`, once `release` is delivered."
  [release bind admitted]
  (deref release run-timeout-ms nil)
  (bind admitted))

(defn- ^{:stratum 1} drain!
  "Wait until each of `threads` has ended, for at most `run-timeout-ms` each."
  [threads]
  (run! (fn [^Thread thread] (.join thread run-timeout-ms)) threads))

(defn ^{:stratum 1} await-run
  "The result of run `run-id` on `backend`, or the anomaly when the run was
   still going after `run-timeout-ms` or the wait was interrupted. The run
   is then cancelled and waited for once more, so it does not publish into
   a directory its caller is about to delete. An interrupt would end that
   wait at once, so the flag is clear during it and set again after. A
   stage that never returns cannot be stopped."
  [backend run-id]
  (let [result (pr-run/await-result backend run-id run-timeout-ms)]
    (when (anomaly/anomaly? result)
      (let [interrupted? (Thread/interrupted)]
        (pr-run/cancel-execution backend run-id)
        (pr-run/await-result backend run-id run-timeout-ms)
        (when interrupted?
          (.interrupt (Thread/currentThread)))))
    result))

(defn ^{:stratum 1} run-in-fresh-jvm
  "Run the plan in `json` in a new JVM that has the gate's credential set,
   publishing in `dir`. Returns the worker's report, or {:failed <how the
   process ended>}."
  [json dir]
  (let [plan-file   (io/file dir "plan.json")
        report-file (io/file dir "report.edn")
        java        (str (io/file (System/getProperty "java.home") "bin" "java"))
        command     ["env" (str fx/credential-variable "=" fx/credential-value)
                     java "-cp" (System/getProperty "java.class.path") "clojure.main"
                     "-m" worker-namespace (str plan-file) (str dir) (str report-file)]]
    (spit plan-file json)
    (let [ended (subprocess/run-bounded command {:timeout-ms fresh-jvm-timeout-ms
                                                 :grace-ms   fresh-jvm-grace-ms})]
      (if (and (= 0 (:exit ended)) (.isFile report-file))
        (edn/read-string (slurp report-file))
        {:failed ended}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-through-backend
  "Submit `admitted` twice to the recording backend over a local one and
   await it, publishing in `dir`. No run binds the plan before the second
   submit has answered, so every run that a submit started is still live
   then: :live-runs counts them. Each has ended before its calls and files
   are read. :submitted holds both answers, :json the plan as it crossed,
   and :run the summary."
  [admitted dir]
  (let [run-id    (:plan/run-id admitted)
        calls     (atom [])
        log       (atom [])
        release   (promise)
        worker    (update (registry/worker calls dir) :bind #(partial bind-once-released release %))
        backend   (pr-run/recording-backend (pr-run/local-backend worker) log)
        submitted [(pr-run/submit backend admitted) (pr-run/submit backend admitted)]
        live      (run-threads run-id)
        _         (deliver release true)
        result    (await-run backend run-id)
        _         (drain! live)]
    {:submitted    submitted
     :live-runs    (count live)
     :execution-id (:execution/id result)
     :json         (:recorded/plan (first @log))
     :operations   (mapv :recorded/op @log)
     :run          (summary/summary result @calls dir)}))

(comment
  (run-through-local-api (plan/admit fx/request nil) "target"))
