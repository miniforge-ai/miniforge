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
(ns ai.miniforge.cursor-store.store
  "File-based cursor persistence.

   Stratification (intra-namespace):
   Layer 0 — no in-ns deps: cursor-file, normalize-for-storage,
             read-edn, write-edn, temp-file, write-synced!, move-target!.
   Layer 1 — existing-cursors, the single read of the file both public
             calls need.
   Layer 2 — the public I/O (save-cursors, load-cursors). Both sit here
             so the persistence API stays at one stratum; save reads
             the file too, since it merges over what is already there."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.pprint :as pp]
            [ai.miniforge.coerce.interface :as coerce]
            [ai.miniforge.cursor-store.messages :as msg]
            [ai.miniforge.logging.interface :as log]
            [ai.miniforge.schema.interface :as schema])
  (:import [java.io FileOutputStream StringWriter]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files StandardCopyOption]))

;------------------------------------------------------------------------------ Layer 0

;; Pure helpers.
(defn- ^{:stratum 0} cursor-file
  "Derive cursor EDN file from a pipeline file path.
   <pipeline-dir>/.cursors/<pipeline-filename>"
  [pipeline-path]
  (let [f   (io/file pipeline-path)
        dir (or (.getParentFile f) (io/file "."))]
    (io/file dir ".cursors" (.getName f))))

(defn- ^{:stratum 0} normalize-for-storage
  "Re-key {stage-uuid → cursor-entry} to {[stage-name schema-name] → cursor-entry}.
   Entries missing stage-name or schema-name are dropped with a warning.

   The key has to survive between runs, which rules out both of the
   identifiers a cursor entry carries alongside them: each depends on
   something other than the pipeline. `:stage/id` derives from the
   request key the run was admitted under, so the same pipeline run
   under another key has other ids. `:stage/connector-ref` derives from
   the symbolic `:conn/…` ref, so stages that share a connector share
   it. `:stage/name` comes verbatim from the pipeline EDN — the same
   string an env config uses to key its per-stage overrides, so the pack
   format already depends on it being stable and unique within a
   pipeline."
  [logger cursor-map]
  (reduce-kv
   (fn [acc _id entry]
     (let [sname  (:stage/name entry)
           schema (:stage/schema-name entry)]
       (if (and sname schema)
         (assoc acc [sname schema] entry)
         (do (when logger
               (log/warn logger :cursor-store :cursor-store/entry-dropped
                         {:message (msg/t :store/entry-dropped)
                          :data {:stage/name (get entry :stage/name "unknown")}}))
             acc))))
   {}
   cursor-map))

(defn- ^{:stratum 0} read-edn
  "Parse an EDN string, normalizing instants exactly as the write side
   does.

   EDN's `#inst` reader produces a `java.util.Date`, so a cursor file
   containing `#inst \"…\"` loads a Date no matter how careful the
   writer was — a hand-edited file is enough, and `#inst` is the
   obvious thing for a human to type. Reading through the same
   normalizer makes the store's guarantee a property of the store
   rather than of whoever last wrote the file: a timestamp read out of
   here is an ISO-8601 string."
  [s]
  (coerce/stringify-instants (edn/read-string s)))

(defn- ^{:stratum 0} write-edn
  "Render a value to a pretty-printed EDN string, with every instant
   normalized to an ISO-8601 string first.

   Both halves of that matter. pprint emits
   `#object[java.time.Instant ...]` for an Instant, which is not
   readable EDN at all. A `java.util.Date` is the quieter problem: it
   pprints as `#inst` and reads back as a Date, so the file is valid
   and nothing fails — but `connector-http`'s `parse-timestamp`
   requires a string, returns nil for a Date, and `after-cursor?`
   then falls through to its no-watermark branch and re-ingests
   every record. Normalizing by type is what keeps a persisted
   cursor readable by the connector that has to honour it."
  [v]
  (let [sw (StringWriter.)]
    (pp/pprint (coerce/stringify-instants v) sw)
    (str sw)))

(defn- ^{:stratum 0} temp-file
  "Return a sibling temp path for atomic write: <dir>/<name>.<uuid>.tmp"
  ^java.io.File [^java.io.File target]
  (io/file (.getParentFile target)
           (str (.getName target) "." (random-uuid) ".tmp")))

(defn- ^{:stratum 0} write-synced!
  "Write content to file as UTF-8 and force it to the device, so the
   bytes are on disk before the rename that publishes them. Without the
   force, a host crash after the rename can still leave an empty file."
  [^java.io.File file ^String content]
  (with-open [out (FileOutputStream. file)]
    (.write out (.getBytes content StandardCharsets/UTF_8))
    (.force (.getChannel out) true)))

(defn- ^{:stratum 0} move-target!
  "Atomically replace target with tmp using ATOMIC_MOVE + REPLACE_EXISTING."
  [^java.io.File tmp ^java.io.File target]
  (Files/move (.toPath tmp)
              (.toPath target)
              (into-array java.nio.file.CopyOption
                          [StandardCopyOption/ATOMIC_MOVE
                           StandardCopyOption/REPLACE_EXISTING])))

;------------------------------------------------------------------------------ Layer 1

;; File access, and the public I/O that shares it.
(defn- ^{:stratum 1} existing-cursors
  "Return a schema result containing cursors already persisted for this
   pipeline, or nil cursors when no file exists yet. Malformed persisted
   content stays on the value path used by both public operations.

   A file that exists but does not hold a map is a failure, not an
   empty one. `edn/read-string` returns nil for an empty file, and a
   run killed mid-write leaves exactly that — so reading nil as `no
   cursors yet` would restart every stage from scratch and report the
   run a success, which is the silent full re-ingest this store exists
   to prevent."
  [^java.io.File file]
  (if-not (.exists file)
    (schema/success :cursors nil)
    (let [value (read-edn (slurp file))]
      (if (map? value)
        (schema/success :cursors value)
        (schema/failure :cursors
                        (msg/t :store/not-a-map {:path (str file)})
                        {:path (str file) :type (type value)})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} save-cursors
  "Persist connector cursors to <pipeline-dir>/.cursors/<pipeline-filename>.
   cursor-map is the raw {stage-uuid → cursor-entry} map from
   :pipeline-run/connector-cursors, re-keyed for cross-run lookup and
   merged over what is already on disk.

   Merged rather than replaced, because a stage that produced no cursor
   this run has not invalidated the one it produced last run. A source
   with nothing new returns no cursor at all — `connector-http`'s
   `last-record-cursor` is nil for an empty result set — so replacing
   the file would erase that stage's watermark and re-ingest its whole
   history next run, while every other stage in the same pipeline
   carried on advancing normally.

   Returns schema/success with the full persisted map, or schema/failure."
  [logger pipeline-path cursor-map]
  (try
    (let [normalized (normalize-for-storage logger cursor-map)
          file       (cursor-file pipeline-path)
          persisted-result (existing-cursors file)]
      (if (schema/failed? persisted-result)
        persisted-result
        (let [persisted (merge (:cursors persisted-result) normalized)]
          (if (empty? normalized)
            (do (when logger
                  (log/info logger :cursor-store :cursor-store/no-cursors
                            {:message (msg/t :store/no-cursors)}))
                (schema/success :cursors persisted))
            (let [dir (.getParentFile file)
                  tmp (temp-file file)]
              (.mkdirs dir)
              (try
                (write-synced! tmp (write-edn persisted))
                (move-target! tmp file)
                (finally
                  (.delete tmp)))
              (when logger
                (log/info logger :cursor-store :cursor-store/saved
                          {:message (msg/t :store/saved {:count     (count normalized)
                                                          :persisted (count persisted)})
                           :data {:count     (count normalized)
                                  :persisted (count persisted)
                                  :path      (str file)}}))
              (schema/success :cursors persisted))))))
    (catch Exception e
      (when logger
        (log/error logger :cursor-store :cursor-store/write-failed
                   {:message (msg/t :store/write-failed {:error (.getMessage e)})
                    :data {:path pipeline-path :error (.getMessage e)}}))
      (schema/failure :cursors (.getMessage e)))))

(defn ^{:stratum 2} load-cursors
  "Load persisted cursors for a pipeline. Returns schema/success with
   :cursors key (map keyed by [stage-name schema-name]).
   Returns schema/success with {} on first run (no file yet).
   Returns schema/failure when a file that does exist cannot be read.
   The try covers the slurp as well as the parse, so a permissions or
   other I/O failure surfaces the same way a malformed file does —
   callers must not treat a read failure here as impossible."
  [logger pipeline-path]
  (try
    (let [file    (cursor-file pipeline-path)
          loaded (existing-cursors file)]
      (if (schema/failed? loaded)
        loaded
        (if-let [cursors (:cursors loaded)]
          (do (when logger
                (log/info logger :cursor-store :cursor-store/loaded
                          {:message (msg/t :store/loaded {:count (count cursors)})
                           :data {:count (count cursors) :path (str file)}}))
              (schema/success :cursors cursors))
          (do (when logger
                (log/info logger :cursor-store :cursor-store/first-run
                          {:message (msg/t :store/first-run)}))
              (schema/success :cursors {})))))
    (catch Exception e
      (when logger
        (log/error logger :cursor-store :cursor-store/read-failed
                   {:message (msg/t :store/read-failed {:error (.getMessage e)})
                    :data {:path pipeline-path :error (.getMessage e)}}))
      (schema/failure :cursors (.getMessage e)))))
