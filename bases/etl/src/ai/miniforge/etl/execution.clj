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
  "Runs an admitted plan as a durable run, on the execution backend that the
   caller names, and puts on disk what the run leaves."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.etl.cursors :as cursors]
   [ai.miniforge.etl.outcomes :as outcomes]
   [ai.miniforge.etl.runs :as runs]
   [ai.miniforge.pipeline-run-store.interface :as run-store]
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
   under, then its cursors, then record in the store that the run `owned`
   ended. The cursors come second because a record the run left out is not
   read again once they move past it: until its outcome is on disk, they
   stay where they were. The end comes last, so a process that dies before
   it leaves a run that can be resumed. A run that its journal could not
   follow is not over, and may be another process's by now: it leaves
   nothing, and is marked :run/unfinished?."
  [context pipeline-path {:keys [plan pipeline]} owned result]
  (if (:journal/anomaly result)
    (assoc result :run/unfinished? true)
    (->> result
         (outcomes/keep-outcomes! pipeline-path (:plan/request-key plan))
         (cursors/persist-cursors! (:logger context) pipeline-path pipeline)
         (runs/end! owned))))

(defn ^{:stratum 0} refused
  "A run failure for an anomaly raised before the run started, as when
   admission refuses the pipeline or the named backend does not exist."
  [refusal]
  (schema/failure :pipeline-run (:anomaly/message refusal) {:anomaly refusal}))

(defn- ^{:stratum 0} with-pinned-earlier-run
  "`context` with the earlier run that the run `owned` is pinned to, when
   the context has none: a resumed run goes on from the run it began with,
   which its caller need not name again. Returns schema/success :context,
   or a failure when that run's outcomes cannot be read."
  [pipeline-path owned context]
  (let [run-id (when-not (:pipeline-run/recovers context) (runs/recovers owned))
        found  (when run-id (outcomes/earlier-run pipeline-path run-id))]
    (cond
      (nil? found)           (schema/success :context context)
      (schema/failed? found) (schema/failure :pipeline-run (:error found))
      :else                  (schema/success :context (assoc context :pipeline-run/recovers (:earlier found))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} as-owned
  "`context` for the worker of the run `owned`: with that run, the
   watermark that `pipeline` left, and the earlier run it goes on from. The
   watermark is read here, once the run is owned. Read before, another run
   could move it in between, and this one would read again what that one
   delivered. Returns schema/success :context, or the failure to read the
   watermark or the earlier run."
  [pipeline-path pipeline owned context]
  (let [primed (cursors/prime-context (:logger context) pipeline-path pipeline (assoc context :pipeline-run/owned owned))]
    (if (schema/failed? primed)
      primed
      (with-pinned-earlier-run pipeline-path owned (:context primed)))))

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
   pipeline at `pipeline-path`. This process owns the run while it lasts, as
   `runs/own!` says; a run that it may not own fails before any stage runs,
   as does one whose watermark or earlier run cannot be read. The backend's
   worker runs the plan under `context`, which also names the backend,
   under :execution/backend, and finds the owned run there under
   :pipeline-run/owned, with the watermark as `as-owned` reads it. When the
   run is over its record outcomes and its cursors are written, and only
   then does the store say that it ended, as `keep-run!` does. Returns the
   run's result: with :run/unfinished? true when the run is not over and
   the next plain run would wait for it, as `runs/end!` says, and with the
   number of stages that had ended before under :run/resumed-stages when
   it was resumed."
  [pipeline-path {:keys [plan] :as admission} context]
  (let [owning (runs/own! pipeline-path plan context)
        owned  (:owned owning)]
    (if (schema/failed? owning)
      owning
      (try
        (let [ready  (as-owned pipeline-path (:pipeline admission) owned context)
              worker (assoc (select-keys admission [:bind :connectors]) :context (:context ready))
              result (if (schema/failed? ready) ready (run-on-backend plan worker context))
              kept   (persist-uninterrupted (partial keep-run! context pipeline-path admission owned result))]
          (merge kept (select-keys owning [:run/resumed-stages])))
        (finally
          (run-store/release-run! owned))))))

(comment
  (execute! "pipeline.edn" {:plan nil} {:runs/unfinished :resume}))
