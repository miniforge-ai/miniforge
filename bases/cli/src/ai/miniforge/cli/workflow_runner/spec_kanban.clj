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
(ns ai.miniforge.cli.workflow-runner.spec-kanban
  "Work-spec kanban lifecycle: specs that live under `work/` move
   through in-progress/done/failed folders as their workflow runs.
   Split out of `ai.miniforge.cli.workflow-runner` (rule 210: the
   parent namespace measured 10 real layers, max 3; each concern moves
   to its own layer-coherent file)."
  (:require
   [babashka.fs :as fs]
   [clojure.string :as str]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.workflow.interface :as workflow]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private work-dirs
  "Kanban folder structure under work/."
  {:in-progress "work/in-progress"
   :done        "work/done"
   :failed      "work/failed"})

(defn- ^{:stratum 0} completion-folder
  "The kanban folder a finished run's spec moves to; nil for a cancelled
   run, whose spec stays where it is."
  [result]
  (get {:completed :done :failed :failed} (workflow/run-outcome result)))

(defn- ^{:stratum 0} work-spec?
  "True when the spec provenance points to a file under work/."
  [provenance]
  (when-let [source (:source-file provenance)]
    (str/starts-with? (str source) "work/")))

(defn- ^{:stratum 0} warn-unrecorded!
  "Warn on stderr that the manifest could not be pointed at NEW-PATH, the
   RECORDED anomaly saying why: a later resume would look for the spec at
   its old place."
  [new-path recorded]
  (binding [*out* *err*]
    (println (messages/t :workflow-runner/spec-path-not-recorded
                         {:path (str new-path) :error (:anomaly/message recorded)}))))

(defn- ^{:stratum 0} warn-not-filed!
  "Warn on stderr that a thrown run's spec could not be filed, for ERROR."
  [error]
  (binding [*out* *err*]
    (println (messages/t :workflow-runner/finish-spec-on-throw-failed {:error error}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} try-filing!
  "Call FILE!, which files the spec of a run that threw, without letting its
   failure replace the run's exception: returns what FILE! returns, or nil
   when it threw, after warning on stderr that the spec could not be filed.
   An interrupt during it is kept on the thread."
  [file!]
  (try+
    (file!)
    (catch InterruptedException ie
      (.interrupt (Thread/currentThread))
      (warn-not-filed! (ex-message ie))
      nil)
    (catch Object _
      (warn-not-filed! (or (:anomaly/message (:object &throw-context))
                           (ex-message (:throwable &throw-context))))
      nil)))

(defn- ^{:stratum 1} move-spec!
  "Move a work spec file to the target kanban folder.
   No-op if the spec isn't under work/ or the file doesn't exist."
  [provenance target-key]
  (when (work-spec? provenance)
    (let [source (str (:source-file provenance))
          target-dir (get work-dirs target-key)]
      (when (and target-dir (fs/exists? source))
        (fs/create-dirs target-dir)
        (let [target (str target-dir "/" (fs/file-name source))]
          (fs/move source target {:replace-existing true})
          target)))))

(defn- ^{:stratum 1} record-spec-move!
  "Point run RUN-ID's checkpoint manifest, under CHECKPOINT-ROOT (nil: the
   default root), at the spec's new place NEW-PATH, warning when it could
   not be. Without a run id there is no manifest of this run's: nothing is
   recorded. A run with no manifest is left as it is (`record-spec-path!`
   returns nil)."
  [run-id checkpoint-root new-path]
  (let [recorded (when run-id
                   (workflow/record-spec-path! (str run-id)
                                               (str (fs/absolutize new-path))
                                               (cond-> {} checkpoint-root
                                                       (assoc :checkpoint/root checkpoint-root))))]
    (when (anomaly/anomaly? recorded)
      (warn-unrecorded! new-path recorded))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} move-spec-to-in-progress!
  "Move a work spec to in-progress when execution starts.
   Returns updated provenance with new source-file path,
   or the original provenance if the move was a no-op."
  [provenance]
  (if-let [new-path (move-spec! provenance :in-progress)]
    (assoc provenance :source-file new-path)
    provenance))

(defn ^{:stratum 2} move-spec-on-completion!
  "Move a work spec to done or failed based on workflow result. A cancelled
   run's spec stays in in-progress: it neither finished nor failed."
  [provenance result]
  (when-let [target (completion-folder result)]
    (move-spec! provenance target)))

(defn ^{:stratum 2} start-spec!
  "`move-spec-to-in-progress!` for a run's input, keeping its spec
   traceable. Takes the spec's digest (the one its reader recorded, else
   the file's, before the move) and returns
   `[provenance workflow-input]`: the provenance updated as
   `move-spec-to-in-progress!` does, and the input carrying the file's
   absolute location after the move (`:spec/location`) and that digest
   (`:spec/hash`). The run's checkpoint manifest records both, so resume
   can check the spec. `:spec/path` stays as given: PR provenance uses it."
  [workflow-input provenance]
  (let [spec-path (:spec/path workflow-input)
        ;; The digest of the text that was parsed, when the reader took
        ;; one; hashing the file now could describe an edited spec.
        spec-hash (or (get-in workflow-input [:provenance :content-hash])
                      (some-> spec-path workflow/spec-file-hash))
        new-path (move-spec! provenance :in-progress)
        location (or new-path spec-path)]
    [(cond-> provenance new-path (assoc :source-file new-path))
     (cond-> workflow-input
       location (assoc :spec/location (str (fs/absolutize location)))
       spec-hash (assoc :spec/hash spec-hash))]))

(defn ^{:stratum 2} finish-spec!
  "`move-spec-on-completion!` that also points the run's checkpoint
   manifest at the spec's new place (work/done or work/failed), so a later
   resume still finds it. The manifest is the one the pipeline wrote,
   under the result's `:execution/id` and `:execution/checkpoint-root`;
   a run that never reached the pipeline has none. Returns the new path, nil when nothing moved.
   A manifest that could not be updated (an I/O failure, or the run's
   checkpoint lock staying busy) is warned about on stderr: a later resume
   would look for the spec at its old place."
  [provenance result]
  (when-let [new-path (some->> (completion-folder result) (move-spec! provenance))]
    ;; Under the root the run checkpointed to, which a per-execution
    ;; :checkpoint/root moves away from the default.
    (record-spec-move! (:execution/id result) (:execution/checkpoint-root result) new-path)
    new-path))

(defn ^{:stratum 2} finish-spec-on-throw!
  "`finish-spec!` for a run that failed by throwing, so it has no result:
   moves the spec to work/failed/ and points the run's checkpoint manifest
   there. Returns nil and never throws, so the caller can rethrow the run's
   own exception. Not for an interrupted run: that is a cancellation, whose
   spec stays where it is, as `finish-spec!` leaves a cancelled run's.

   - `provenance` — the run's spec provenance, as `start-spec!` returned it.
   - `owner`      — `{:run-id :checkpoint-root}`: the id the pipeline held
                    the owner lock for and the root it pinned, or nil when
                    it held none. A manifest under the id it asked for is
                    then another run's, so only the file moves.

   Given an owner, call it while the run still holds its owner lock
   (run-pipeline's `:on-run-thrown`): a retry that claimed the run would own
   the spec and the manifest.

   A spec not under work/ is not moved. A run with no manifest only moves the
   file (`record-spec-path!` returns nil); a manifest that could not be
   updated is warned about on stderr, as `finish-spec!` does. A failure to
   move the spec is also warned about on stderr; an interrupt during it is
   kept on the thread (`try-filing!`)."
  [provenance {:keys [run-id checkpoint-root]}]
  (try-filing! #(some->> (move-spec! provenance :failed) (record-spec-move! run-id checkpoint-root)))
  nil)
