;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.runs
  "Running the suite as its tests do: on a target file, with fixed build
   facts, reading back the report it wrote."
  (:require
   [ai.miniforge.hosting-target.interface :as sut]
   [babashka.fs :as fs]
   [clojure.edn :as edn]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} build
  "The build facts every run records, so no run reads the checkout."
  {:build/git-sha (str/join (repeat 40 "a")) :build/clean? true :build/deps-hash (str/join (repeat 64 "b"))})

(defn- ^{:stratum 0} report-in
  "The report a run wrote under `directory`, or nil."
  [directory]
  (some-> (first (fs/glob directory "reports/**.edn")) fs/file slurp edn/read-string))

(defn- ^{:stratum 0} by-criterion
  "`report`'s rows, by criterion id."
  [report]
  (into {} (map (juxt :criterion/id identity)) (:report/criteria report)))

(defn ^{:stratum 0} statuses
  "A run's criteria, by status, for the need named `need`."
  [{:keys [rows]} need]
  (-> (group-by :criterion/status (filter #(= need (namespace (:criterion/id %))) (vals rows)))
      (update-vals #(set (map (comp name :criterion/id) %)))))

(defn- ^{:stratum 0} adapter-entry
  "A target file's entry for an adapter: its name, and its settings when
   given."
  [[adapter settings]]
  (cond-> {:adapter/name adapter} settings (assoc :adapter/settings settings)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run
  "Run the suite on the target file `file`: its `:exit` code, the `:rows`
   of its report by criterion, the whole `:report`, and the text it
   printed as `:out` and `:err`."
  [file directory]
  (let [options {:out-dir (str (fs/path directory "reports")) :build-fn (constantly build)}
        err (java.io.StringWriter.)
        exit (promise)
        out (with-out-str (deliver exit (binding [*err* err] (sut/qualify! ["bb" "qualify" file] options))))
        report (report-in directory)]
    {:exit @exit :report report :out out :err (str err) :rows (by-criterion report)}))

(defn ^{:stratum 1} target
  "The text of a target file with `adapters`, each a name and settings."
  [adapters]
  (let [entries (update-vals adapters adapter-entry)]
    (pr-str {:target/id :owned :target/adapters entries})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-text
  "Run the suite on a target file that holds `text`."
  [text]
  (fs/with-temp-dir [directory {}]
    (let [file (str (fs/path directory "target.edn"))]
      (spit file text)
      (run file directory))))
