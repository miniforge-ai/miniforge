;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.persistence.files
  "Read workflow files and the lightweight local index."
  (:require [ai.miniforge.config.interface :as config]
            [ai.miniforge.event-stream.interface :as stream]
            [ai.miniforge.tui-views.persistence.timeline :as timeline]
            [clojure.edn :as edn]
            [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} safe-read-edn
  "Read a single EDN value from a string, returning nil on parse errors.
   Uses a :default tagged-literal handler so unknown tags (e.g. a stale
   #object from pre-fix events) don't crash the parse."
  [s]
  (try
    (edn/read-string {:default tagged-literal} s)
    (catch Exception _ nil)))

(defn ^{:stratum 0} events-dir
  "Get the events directory path. Returns a java.io.File."
  []
  (io/file (config/miniforge-home) "events"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-events
  "Read all valid EDN events from a workflow file in file order."
  [file]
  (try
    (with-open [rdr (io/reader file)]
      (->> (line-seq rdr)
           (keep safe-read-edn)
           vec))
    (catch Exception _
      [])))

(defn ^{:stratum 1} quick-named-workflow?
  "Fast check: read only the first few lines of a file to see if it contains
   a workflow/started event with a real (non-test) named spec. Avoids parsing
   the entire file for test artifacts, anonymous sub-workflows, or phase-only
   traces."
  [^java.io.File file]
  (try
    (with-open [rdr (io/reader file)]
      (loop [n 0]
        (when (< n 5)
          (if-let [line (.readLine rdr)]
            (let [evt (safe-read-edn line)]
              (if (= :workflow/started (:event/type evt))
                (timeline/real-workflow? evt)
                (recur (inc n))))
            false))))
    (catch Exception _ false)))

(defn ^{:stratum 1} index-file
  "Returns the index file path."
  [& [{:keys [dir]}]]
  (io/file (or dir (events-dir)) "index.edn"))

(defn ^{:stratum 1} archive-dir
  "Get the archive directory path."
  [& [{:keys [dir]}]]
  (io/file (or dir (events-dir)) "archive"))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} workflow-events [id {:keys [dir]}]
  (let [root (or dir (events-dir))]
    (or (stream/read-layout-events root id)
        (when (and (some? id) (not (re-find #"[/\\]" (str id))))
          (read-events (io/file root (str id ".edn")))))))

(defn ^{:stratum 2} read-index
  "Read the workflow index from disk. Returns map of {workflow-id -> entry}."
  [& [opts]]
  (let [f (index-file opts)]
    (if (.exists f)
      (try
        (let [entries (edn/read-string (slurp f))]
          (if (map? entries) entries {}))
        (catch Exception _ {}))
      {})))

(defn ^{:stratum 2} write-index!
  "Write the workflow index to disk. entries is a map of {workflow-id -> entry}."
  [entries & [opts]]
  (let [f (index-file opts)]
    (.mkdirs (.getParentFile f))
    (spit f (pr-str entries))))

(comment :leave-this-here)
