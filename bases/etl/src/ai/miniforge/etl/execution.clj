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
(ns ai.miniforge.etl.execution
  "Runs an admitted plan on the execution backend that the caller names, and
   puts on disk what the run leaves."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.etl.cursors :as cursors]
   [ai.miniforge.etl.outcomes :as outcomes]
   [ai.miniforge.pipeline-runner.interface :as pr-run]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} await-draining
  "Wait for run `id` on `backend` to end, and return its result. When the
   caller's thread is interrupted out of the wait, the backend says so with
   an anomaly and the interrupt flag set; the run is then cancelled and
   awaited again, so its result, :completed when the cancel came during
   its last stages, still reaches cursor persistence. The flag is set
   again before this returns."
  [backend id]
  (loop [interrupted? false]
    (let [result (pr-run/await-result backend id Long/MAX_VALUE)]
      (if (and (anomaly/anomaly? result) (Thread/interrupted))
        (do (pr-run/cancel-execution backend id)
            (recur true))
        (do (when interrupted?
              (.interrupt (Thread/currentThread)))
            result)))))

(defn- ^{:stratum 0} persist-uninterrupted
  "Call `persist` with the thread's interrupt flag clear, and set the flag
   again afterwards if it was set. The cursor store must not see a pending
   interrupt: its pprint runs STM transactions, which consume one, so the
   caller would lose it; and a FileChannel force that met one would close
   the channel and fail the watermark write."
  [persist]
  (let [interrupted? (Thread/interrupted)]
    (try
      (persist)
      (finally
        (when interrupted?
          (.interrupt (Thread/currentThread)))))))

(defn- ^{:stratum 0} keep-run!
  "Write the run's record outcomes, under the key its plan was admitted
   under, then its cursors. The cursors come second because a record the
   run left out is not read again once they move past it: until its outcome
   is on disk, they stay where they were."
  [context pipeline-path {:keys [plan pipeline]} result]
  (->> result
       (outcomes/keep-outcomes! pipeline-path (:plan/request-key plan))
       (cursors/persist-cursors! (:logger context) pipeline-path pipeline)))

(defn ^{:stratum 0} refused
  "A run failure for an anomaly raised before the run started, as when
   admission refuses the pipeline or the named backend does not exist."
  [refusal]
  (schema/failure :pipeline-run (:anomaly/message refusal) {:anomaly refusal}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-on-backend
  "Run admitted `plan` on the backend `context` names under
   :execution/backend, :local when it names none, and wait for its result,
   as `await-draining` does. A kind this runner does not have fails the
   run before any stage runs."
  [plan worker context]
  (let [backend (pr-run/select-backend {:local (pr-run/local-backend worker)}
                                       (get context :execution/backend :local))]
    (if (anomaly/anomaly? backend)
      (refused backend)
      (let [submitted (pr-run/submit backend plan)
            result    (if (anomaly/anomaly? submitted)
                        submitted
                        (await-draining backend (:execution/id submitted)))]
        (if (anomaly/anomaly? result)
          (refused result)
          result)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute!
  "Run the plan of `admission`, {:plan :bind :pipeline :connectors}, of the
   pipeline at `pipeline-path`. The backend's worker runs it under `context`,
   which also names the backend, under :execution/backend. When the run is
   over its record outcomes and its cursors are written, as `keep-run!`
   does. Returns the run's result."
  [pipeline-path {:keys [plan] :as admission} context]
  (let [worker (assoc (select-keys admission [:bind :connectors]) :context context)
        result (run-on-backend plan worker context)]
    (persist-uninterrupted (partial keep-run! context pipeline-path admission result))))

(comment
  (execute! "pipeline.edn" {:plan nil} {:execution/backend :local}))
