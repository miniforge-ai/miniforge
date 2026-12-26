;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.local-sink
  "Miniforge's local audit sink as a target of its conformance fixture, with
   the hooks that tamper with its files."
  (:require
   [ai.miniforge.audit-sink.interface :as audit-sink]
   [ai.miniforge.audit-sink.interface.protocol :as audit]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} first-sequence
  "The sequence number of a sink's first entry."
  1)

(defn- ^{:stratum 0} files-in
  "Where the sink in `folder` keeps its `:entries` and its `:ledger`."
  [folder]
  {:entries (str (fs/path folder "entries")) :ledger (str (fs/path folder "ledger"))})

(defn- ^{:stratum 0} open
  "The sink over `files-in` a folder, opened as a new process would. Each
   has a ledger of its own, so all can share one sink id."
  [{:keys [entries ledger]}]
  (let [sink-id "local"]
    (audit-sink/chained-sink (audit-sink/directory-entries entries) (ledger-store/journal-ledger ledger) sink-id)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} rewrite!
  "Put in place of entry `sequence` the one the sink would write there for
   `record`: another sink, in a new folder under `folder`, is given the
   records before it and then `record`, and its entry replaces this one's."
  [folder {:keys [entries] :as files} sequence record]
  (let [other (files-in (fs/create-temp-dir {:dir folder}))
        sink (open other)
        before (map :audit/record (audit/read-range (open files) first-sequence sequence))]
    (run! (partial audit/append! sink) (concat before [record]))
    (fs/copy (audit-sink/directory-entry-file (:entries other) sequence)
             (audit-sink/directory-entry-file entries sequence)
             {:replace-existing true})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} target
  "A target over a new sink in `folder`."
  [folder]
  (let [{:keys [entries] :as files} (files-in folder)]
    {:open (partial open files)
     :rewrite! (partial rewrite! folder files)
     :delete! (comp fs/delete (partial audit-sink/directory-entry-file entries))}))

;------------------------------------------------------------------------------ Rich Comment
(comment (target "/tmp/hosting-target/sink"))
