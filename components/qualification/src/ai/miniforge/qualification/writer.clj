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
(ns ai.miniforge.qualification.writer
  "Write a report as EDN and JSON under an output directory, one directory
   per gate and one file pair per run. Each file is written in full to a
   synced temp file beside it, then hard-linked into place and the directory
   synced, so a crash never leaves a partial report under a report's name."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.qualification.messages :as msg]
   [ai.miniforge.qualification.vocabulary :as vocab]
   [cheshire.core :as json]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import [java.nio.file Files LinkOption OpenOption StandardOpenOption]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} gate-directory
  "`:pipeline/preflight` → \"pipeline.preflight\". Any character outside
   letters, digits, `_` and `-` in either part becomes `_`, so a gate id
   cannot name a path separator or a `..` component."
  [gate-id]
  (str (str/replace (namespace gate-id) #"[^A-Za-z0-9_-]" "_")
       "."
       (str/replace (name gate-id) #"[^A-Za-z0-9_-]" "_")))

(defn- ^{:stratum 0} run-stem
  "The run's start time and the first 12 characters of its commit, or
   \"no-commit\", with anything outside letters, digits and `-` replaced."
  [{:report/keys [started-at build]}]
  (str (str/replace started-at #"[^0-9A-Za-z-]" "-")
       "-"
       (if-let [sha (not-empty (:build/git-sha build))]
         (str/replace (subs sha 0 (min 12 (count sha))) #"[^0-9A-Za-z]" "-")
         "no-commit")))

(defn- ^{:stratum 0} inside?
  "True when `path` normalizes to a location beneath `dir`."
  [dir path]
  (let [base   (.normalize (.toAbsolutePath (.toPath (io/file dir))))
        target (.normalize (.toAbsolutePath (.toPath (io/file path))))]
    (and (not= base target) (.startsWith target base))))

(defn- ^{:stratum 0} edn-text
  "The report as one line of EDN, under the printer settings `run-gate!`
   resets. `pr-str`, not pprint: pprint's base, radix and namespace
   settings would follow the caller, and Babashka has no vars to reset."
  [report]
  (str (pr-str report) "\n"))

(defn- ^{:stratum 0} reads-back?
  "True when `text`, written as UTF-8, reads back as `report`."
  [text report]
  (try+ (= report (edn/read-string (String. (.getBytes ^String text "UTF-8") "UTF-8")))
        (catch Exception _ false)))

(defn- ^{:stratum 0} json-key
  "A map key as JSON text: a keyword keeps its namespace, `:report/gate-id`
   → \"report/gate-id\"; any other key is its string form."
  [k]
  (if (keyword? k) (subs (str k) 1) (str k)))

(defn- ^{:stratum 0} real-inside?
  "True when `path`'s existing parent resolves (symlinks too) beneath `dir`."
  [dir path]
  (let [no-opts (make-array LinkOption 0)
        base    (.toRealPath (.toPath (io/file dir)) no-opts)
        parent  (.toRealPath (.getParent (.toAbsolutePath (.toPath (io/file path)))) no-opts)]
    (.startsWith parent base)))

(defn- ^{:stratum 0} refusal
  "The write refusal `message-key` names, as an `:invalid-input` anomaly."
  [message-key out-dir paths]
  (anomaly/anomaly :invalid-input (msg/t message-key) {:out-dir out-dir :paths paths}))

(defn- ^{:stratum 0} discard-temp!
  "Delete temp file `p`. `File.delete` reports a failed delete as false
   rather than throwing, so a temp file that cannot be removed stays hidden
   beside the reports, as after a crash, and neither fails a write that
   published nor hides the exception of one that did not."
  [p]
  (.delete (.toFile ^java.nio.file.Path p)))

(defn- ^{:stratum 0} write-temp!
  "Write `text` to a new hidden temp file in `dir`, synced to disk; returns
   its path. A write that fails deletes the temp file."
  [dir text]
  (let [p      (.toPath (io/file dir (str "." (random-uuid) ".tmp")))
        out    (Files/newOutputStream p ^"[Ljava.nio.file.OpenOption;"
                                      (into-array OpenOption [StandardOpenOption/CREATE_NEW StandardOpenOption/WRITE
                                                              StandardOpenOption/SYNC]))
        wrote? (volatile! false)]
    (try (with-open [o out] (.write o (.getBytes ^String text "UTF-8")))
         (vreset! wrote? true)
         p
         (finally (when-not @wrote? (Files/deleteIfExists p))))))

(defn- ^{:stratum 0} link!
  "Hard-link `tmp` at `target`, record `target` in `linked`, then sync `dir`
   and its ancestors; returns nil, or the anomaly the sync returned.
   java.nio throws, replacing nothing, when anything (a symlink too) is at
   `target`, or when the file system has no hard links."
  [tmp target dir linked]
  (Files/createLink (.toPath (io/file target)) tmp)
  (vswap! linked conj target)
  (let [synced (durability/sync-ancestry! (io/file dir))]
    (when (anomaly/anomaly? synced) synced)))

(defn- ^{:stratum 0} unlink!
  "Remove the `linked` report files newest first, syncing `dir` after each
   removal and stopping when a sync fails, so a crash or failure during
   rollback can leave the JSON without its EDN but never the EDN without its
   JSON."
  [linked dir]
  (some (fn [target]
          (Files/deleteIfExists (.toPath (io/file target)))
          (anomaly/anomaly? (durability/sync-ancestry! (io/file dir))))
        (rseq linked)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} json-key-collision?
  "True when a map in `x` has two keys `json-key` writes alike (`:a/b`, \"a/b\")."
  [x]
  (boolean (some #(and (map? %) (not= (count %) (count (into #{} (map json-key) (keys %)))))
                 (tree-seq coll? seq x))))

(defn- ^{:stratum 1} json-text
  "The report as JSON; keys and keyword values keep their namespaces."
  [report]
  (json/generate-string report {:pretty true :key-fn json-key}))

(defn- ^{:stratum 1} publish-pair!
  "Write both bodies to temp files in `dir`, then link the JSON and then the
   EDN into place, syncing `dir` after each link. Returns nil, or the anomaly
   a sync returned. On any failure the files this call linked are removed
   through `unlink!`. Temp files are always discarded; one that cannot be
   removed stays without failing the write. A crash can leave a temp file
   or a JSON without its EDN, never a partial report or an EDN without its
   JSON."
  [dir [json json-body] [edn edn-body]]
  (let [json-tmp (write-temp! dir json-body)]
    (try
      (let [edn-tmp (write-temp! dir edn-body)
            linked  (volatile! [])
            result  (volatile! ::failed)]
        (try (try (vreset! result (or (link! json-tmp json dir linked) (link! edn-tmp edn dir linked)))
                  (finally (when (some? @result) (unlink! @linked dir))))
             (finally (discard-temp! edn-tmp))))
      (finally (discard-temp! json-tmp)))))

(defn ^{:stratum 1} report-paths
  "{:edn path :json path} for `report` under `out-dir`."
  [out-dir report]
  (let [dir  (io/file out-dir (gate-directory (:report/gate-id report)))
        stem (run-stem report)]
    {:edn  (str (io/file dir (str stem ".edn")))
     :json (str (io/file dir (str stem ".json")))}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} write-report!
  "Write `report` under `out-dir` as EDN and JSON; returns the paths. Returns
   an `:invalid-input` anomaly, writing nothing, when a path leaves `out-dir`
   (as written or through a symlink), when JSON would merge two keys or the
   report holds a Java collection the key check cannot see into, or when
   the EDN would not read back as `report`; returns the anomaly a directory
   sync returned. java.nio's own exceptions (a file exists, a write fails, no
   hard links) reach the caller. A failed write leaves no new report file,
   except that a JSON can stay without its EDN when a directory sync also
   fails during rollback: a failure does not prove nothing was published."
  [out-dir report]
  (let [{:keys [edn json] :as paths} (report-paths out-dir report)
        edn-body  (edn-text report)
        json-body (when-not (json-key-collision? report) (json-text report))]
    (or (cond
          (not (and (inside? out-dir edn) (inside? out-dir json))) (refusal :write/path-leaves-out-dir out-dir paths)
          (not json-body)                     (refusal :write/json-key-collision out-dir paths)
          (some vocab/java-collection? (tree-seq coll? seq report)) (refusal :write/java-collection out-dir paths)
          (not (reads-back? edn-body report)) (refusal :write/edn-does-not-read-back out-dir paths))
        (do (io/make-parents edn)
            (if-not (and (real-inside? out-dir edn) (real-inside? out-dir json))
              (refusal :write/directory-resolves-outside out-dir paths)
              (or (publish-pair! (.getParent (io/file edn)) [json json-body] [edn edn-body])
                  paths))))))

(comment
  (report-paths "target/qualification"
                {:report/gate-id :pipeline/preflight
                 :report/started-at "2026-11-08T12:00:00Z"
                 :report/build {:build/git-sha nil}}))
