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
(ns ai.miniforge.etl.runs
  "The durable run of a pack, kept beside its pipeline from before its first
   stage until it has ended, so that another process can go on with it after
   this one died. One process at a time owns it."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.etl.code-pin :as code-pin]
   [ai.miniforge.etl.messages :as msg]
   [ai.miniforge.pipeline-run-store.interface :as run-store]
   [ai.miniforge.schema.interface :as schema]
   [clojure.java.io :as io])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private runs-directory
  "The directory, beside a pipeline's file, that keeps its runs."
  ".runs")

(def ^{:stratum 0} ^:private refusal-messages
  "The message that tells a person why the store refused a run, by the
   store's reason."
  {:store/run-unfinished         :run/unfinished
   :store/run-unknown            :run/nothing-unfinished
   :state/run-ended              :run/nothing-unfinished
   :store/run-owned              :run/owned
   :store/plan-changed           :run/plan-changed
   :store/implementation-changed :run/code-changed})

(defn- ^{:stratum 0} run-name
  "Run id `id`, a UUID or its text, in the one spelling a UUID has. Text
   that is no UUID stays as it is, for the caller that reads the run to
   refuse."
  [id]
  (when id
    (str (or (parse-uuid (str id)) id))))

(defn- ^{:stratum 0} pinned
  "What the store takes to begin or resume a run of `plan`: the plan, and an
   implementation that names this `code`, the `functions` the run registers
   and the earlier run it goes on from, `recovers`, when it has one."
  [plan code functions recovers]
  (let [named          {:code/pin code :run/functions functions}
        implementation (cond-> named recovers (assoc :run/recovers recovers))]
    {:plan           plan
     :implementation implementation}))

(defn- ^{:stratum 0} taken-over
  "{:run/resumed-stages n} when this process took `owned` over from one that
   died, n being the stages that had ended by then; nil when it began the
   run."
  [owned]
  (let [{:run/keys [owner ended-stages]} (run-store/current-state owned)]
    (when (< 1 (:owner/epoch owner))
      {:run/resumed-stages (count ended-stages)})))

(defn- ^{:stratum 0} end-not-recorded
  "`result` as a failure that says its run's end is not in the store, so the
   run is not over. A run that had failed keeps its own error in the
   message; the store's refusal, `cause`, is the failure's anomaly."
  [result cause]
  (let [own    (:error result)
        error  (msg/t (if own :run/failed-end-not-recorded :run/end-not-recorded) {:error own})
        failed (schema/failure :pipeline-run error {:anomaly cause :run/unfinished? true})]
    (merge failed (dissoc result :success? :error :anomaly :run/unfinished?))))

(defn- ^{:stratum 0} awaited?
  "Whether a plain run of the plan waits for the run `owned`: it has not
   ended, and some stage of it started. The store refuses a run on the same
   grounds, with :store/run-unfinished; the two must agree."
  [owned]
  (let [{:run/keys [status stages]} (run-store/current-state owned)]
    (and (= :running status) (boolean (some (comp seq :stage/attempts) (vals stages))))))

(defn- ^{:stratum 0} ended-as [status state]
  (run-store/end-run state {:status status :at (Instant/now)}))

(defn ^{:stratum 0} recovers
  "The id, as text, of the earlier run that `owned` goes on from, whose
   deliveries it does not repeat, or nil."
  [owned]
  (get-in (run-store/current-state owned) [:run/implementation :run/recovers]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} store
  "The store of the runs of the pipeline at `pipeline-path`: the directory
   `context` names, or the one beside the pipeline's file. The file is the
   one a link leads to, as in the pack's request key: a pack reached
   through a link must find the runs it has under its own path."
  [pipeline-path {:runs/keys [directory]}]
  (let [beside (io/file (.getParentFile (.getCanonicalFile (io/file pipeline-path))) runs-directory)]
    (run-store/open-store (or directory beside))))

(defn- ^{:stratum 1} refusal-failure
  "`refusal`, the store's anomaly, as a run failure whose error tells a
   person what to do. A refusal that the base has no words for is named by
   its reason, or by its anomaly type when it has none. The anomaly stays
   under :anomaly."
  [refusal]
  (let [data       (:anomaly/data refusal)
        reason     (get data :refusal/reason (:anomaly/type refusal))
        unfinished (get data :execution (:run data))
        message    (msg/t (get refusal-messages reason :run/store-refused) {:run unfinished :reason reason})]
    (schema/failure :pipeline-run message {:anomaly refusal})))

(defn- ^{:stratum 1} resumed
  "Own the unfinished run of `plan` in `runs`, to go on with it. It keeps
   the earlier run it goes on from, unless `named` names one. Nil, with the
   run left as it is, when the process has no `code` to compare with the
   code that began the run."
  [runs plan code functions named]
  (when code
    (let [found    (run-store/run-state runs (:plan/run-id plan))
          recovers (or named (get-in found [:run/implementation :run/recovers]))]
      (run-store/resume-run! runs (pinned plan code functions recovers)))))

(defn ^{:stratum 1} end!
  "Record in the store that the run of `owned` ended as `result` says, and
   return `result`. A result that has no run, because nothing started, or
   that is marked :run/unfinished? leaves the run as it is. It gets that
   mark when the next plain run would wait for the run: some stage of it
   started, in this process or an earlier one. When the end cannot be
   recorded, the result becomes a failure with that mark."
  [owned result]
  (let [status (get-in result [:pipeline-run :pipeline-run/status])
        over?  (and status (not (:run/unfinished? result)))
        ended  (when over? (run-store/update-run! owned (partial ended-as status)))]
    (cond
      (anomaly/anomaly? ended) (end-not-recorded result ended)
      (awaited? owned)         (assoc result :run/unfinished? true)
      :else                    result)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} own!
  "Own the run of admitted `plan`, of the pipeline at `pipeline-path`, and
   return it as schema/success :owned, or a failure. A run that this process
   took over from one that died also has :run/resumed-stages, the number of
   stages that had ended by then. `context` may have:

     :runs/unfinished   what to do when a process died during this run:
                        :resume goes on with it, and is refused when no run
                        is unfinished; :replace gives it up and begins
                        another. With neither the run is refused.
     :runs/directory    where runs are kept; beside the pipeline's file,
                        the one a link leads to, when nil.
     :outcomes/recover  the id of the earlier run that a new run goes on
                        from. A resumed run keeps the one it has.

   Only the code that began a run may resume it, with the functions that
   the run registered under :transforms and :spawn-fns, so that what it
   stored is not read another way; see `code-pin`. A process that cannot
   hash its code resumes none. The plan is compared with its environment
   as written: what a `${VAR}` placeholder stands for is the resuming
   process's to supply, and is not compared. The caller releases the run
   when it is done with it."
  [pipeline-path plan {:runs/keys [unfinished] :outcomes/keys [recover] :as context}]
  (let [runs      (store pipeline-path context)
        code      @code-pin/loaded
        functions (code-pin/registered context)
        named     (run-name recover)
        begin     (assoc (pinned plan code functions named) :replace? (= :replace unfinished))
        resume?   (= :resume unfinished)
        owned     (if resume? (resumed runs plan code functions named) (run-store/start-run! runs begin))]
    (cond
      (and resume? (nil? code)) (schema/failure :pipeline-run (msg/t :run/code-unpinned))
      (anomaly/anomaly? owned)  (refusal-failure owned)
      :else                     (schema/success :owned owned (taken-over owned)))))

(comment
  (own! "pipeline.edn" nil {:runs/unfinished :resume}))
