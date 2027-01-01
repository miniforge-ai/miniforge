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
(ns ai.miniforge.etl.outcomes
  "What became of each record of a run, kept in a file beside its pipeline:
   <pipeline-dir>/.outcomes/<pipeline-filename>/<run-id>.edn. Each run has
   its own file, so a later run does not replace what an earlier one left
   out. A later run may go on from it. Plain try: the etl base has no
   slingshot dependency (rule 211)."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.coerce.interface :as coerce]
   [ai.miniforge.etl.messages :as msg]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.pipeline-runner.interface :as pr-run]
   [ai.miniforge.schema.interface :as schema]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} outcomes-file
  ^java.io.File [pipeline-path run-id]
  (let [pipeline (.getAbsoluteFile (io/file pipeline-path))]
    (io/file (.getParentFile pipeline) ".outcomes" (.getName pipeline) (str run-id ".edn"))))

(defn- ^{:stratum 0} report
  "What the file says of `run`: which run it was and the key it was
   admitted under, how it ended, the stages that did not complete, and the
   outcome of each record with their totals."
  [request-key {:pipeline-run/keys [stage-runs record-outcomes] :as run}]
  (let [unfinished (remove (comp #{:completed} :status) stage-runs)]
    (assoc (select-keys run [:pipeline-run/id :pipeline-run/pipeline-id :pipeline-run/version
                             :pipeline-run/mode :pipeline-run/status :pipeline-run/started-at
                             :pipeline-run/completed-at :pipeline-run/record-outcomes
                             :pipeline-run/recovers])
           :request/key request-key
           :pipeline-run/record-counts (pr-run/record-counts record-outcomes)
           :pipeline-run/unfinished-stages
           (mapv #(select-keys % [:stage/id :stage/name :status :error-kind :error-message])
                 unfinished))))

(defn- ^{:stratum 0} render
  "`value` as EDN text, however the caller has bound the printer. A print
   limit would cut records out of the file without a word, and the other
   two would write text that does not read back as `value`."
  [value]
  (binding [*print-length*   nil
            *print-level*    nil
            *print-readably* true
            *print-dup*      false]
    (pr-str (coerce/stringify-instants value))))

(defn- ^{:stratum 0} write-new!
  "Write `text` to `file`, which must not exist, and confirm that it is on
   disk. Returns an anomaly when either fails."
  [^java.io.File file text]
  (io/make-parents file)
  (let [written (durability/write-new-text! file text)]
    (if (anomaly/anomaly? written)
      written
      (durability/confirm! file))))

(defn- ^{:stratum 0} save-failure
  "`result` as a failure that also says the outcomes were not written, so
   the run is not over. A run that had failed keeps its own error first."
  [result path refusal]
  (let [unsaved (msg/t :run/outcomes-save-failed {:path path :error (:anomaly/message refusal)})
        error   (str/join "; " (remove nil? [(:error result) unsaved]))
        failed  (merge (schema/failure :pipeline-run error) (dissoc result :success? :error))]
    (assoc failed :run/unfinished? true)))

(defn- ^{:stratum 0} read-run
  "The run `id` that `file` holds, or a failure when the file has no run or
   another one's: that run's deliveries would be taken for those of `id`."
  [^java.io.File file id]
  (try
    (let [run    (edn/read-string (slurp file))
          found  (:pipeline-run/id run)
          params {:path (str file) :run id :found found}]
      (cond
        (= id found)  (schema/success :earlier run)
        (uuid? found) (schema/failure :earlier (msg/t :run/recover-another-run params))
        :else         (schema/failure :earlier (msg/t :run/recover-not-a-run params))))
    (catch Exception e
      (schema/failure :earlier (msg/t :run/recover-unreadable {:path (str file) :error (ex-message e)})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} write-again!
  "Write `text` to `file` as `write-new!` does, in the place of what an
   earlier process of the same run left there."
  [^java.io.File file text]
  (.delete file)
  (write-new! file text))

(defn ^{:stratum 1} earlier-run
  "The run `run-id`, a UUID or its text, as the file its run of the
   pipeline at `pipeline-path` left tells it. Returns schema/success with
   :earlier, or a failure when `run-id` is no UUID, there is no such file,
   or the file does not hold that run."
  [pipeline-path run-id]
  (let [id   (parse-uuid (str run-id))
        file (when id (outcomes-file pipeline-path id))]
    (cond
      (nil? id)            (schema/failure :earlier (msg/t :run/recover-id-invalid {:value run-id}))
      (not (.exists file)) (schema/failure :earlier (msg/t :run/recover-not-found {:run id :path (str file)}))
      :else                (read-run file id))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} keep-outcomes!
  "Write what became of each record of `result`'s run, admitted under
   `request-key`, to a file beside the pipeline at `pipeline-path`, and
   return `result` with the file's path under :outcomes/path. A run that
   has no outcomes, because its pipeline declares no record id or because
   it read no records, writes nothing.

   A file that this run left before its process died is written again: the
   run is not over until its file is on disk. A file that cannot be written
   fails the run, which can then be resumed: the records it left out would
   be named nowhere else, and the cursor must not move past them."
  [pipeline-path request-key {:keys [pipeline-run] :as result}]
  (if (empty? (:pipeline-run/record-outcomes pipeline-run))
    result
    (let [file  (outcomes-file pipeline-path (:pipeline-run/id pipeline-run))
          saved (write-again! file (render (report request-key pipeline-run)))]
      (if (anomaly/anomaly? saved)
        (save-failure result (str file) saved)
        (assoc result :outcomes/path (str file))))))

(comment
  (keep-outcomes! "pipeline.edn" "pipeline.edn" (schema/success :pipeline-run {:pipeline-run/record-outcomes []})))
