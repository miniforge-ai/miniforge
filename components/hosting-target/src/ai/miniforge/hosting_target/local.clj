;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.local
  "Miniforge's own local adapters, as a target file names them. Each
   function takes the adapter's settings and an empty directory of its own
   that lasts for the run, and returns the options its need's fixture takes.
   Nothing here can act as another user of the machine, so no adapter
   supplies the hook of a check that needs one."
  (:require
   [ai.miniforge.artifact.interface :as artifact]
   [ai.miniforge.hosting-target.local-sink :as local-sink]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} adapters-namespaces
  "The namespaces whose adapters are miniforge's own."
  #{(namespace ::adapter) "ai.miniforge.hosting-target.local-registry"})

(defn- ^{:stratum 0} new-folder
  "The path of a new folder under `directory`, free of symbolic links, as
   publication storage requires."
  [directory]
  (str (fs/canonicalize (fs/create-temp-dir {:dir directory}))))

(defn- ^{:stratum 0} cut-off!
  "Put a file where `folder` was, so no store over it reaches its records."
  [folder]
  (fs/delete-tree folder)
  (spit folder ""))

(defn ^{:stratum 0} cluster
  "The Kubernetes provider, on the cluster that `settings`, a
   `config/Cluster`, names. It keeps no files."
  [settings _directory]
  {:cluster-fixture/cluster settings})

(defn- ^{:stratum 0} custody-in
  "A function that opens the key custody of `file-name` under `folder`."
  [folder file-name]
  #(signing/file-custody (fs/file folder file-name)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} key-files
  "A key custody target over two key files in a new folder under
   `directory`."
  [directory]
  (let [folder (new-folder directory)
        open (custody-in folder "key")
        open-other (custody-in folder "other-key")]
    {:open open :open-other open-other}))

(defn- ^{:stratum 1} stored-in
  "A target whose `store`, the key its fixture reads it under, is what
   `open` opens over a new folder under `directory`."
  [store open directory]
  (let [folder (new-folder directory)
        reopen (partial open folder)]
    {store (reopen) :reopen reopen :disconnect! (partial cut-off! folder)}))

(defn ^{:stratum 1} audit-sink
  "Entries in a directory, their checkpoint in a journal ledger."
  [_settings directory]
  {:make-target (comp local-sink/target (partial new-folder directory))})

(defn- ^{:stratum 1} artifact-files
  "An artifact store target over a new folder under `directory`."
  [directory]
  (let [folder (new-folder directory)]
    {:open (partial artifact/create-transit-store {:dir folder}) :disconnect! (partial cut-off! folder)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} artifact-store
  "Artifacts and their links in Transit files."
  [_settings directory]
  {:make-target (partial artifact-files directory)})

(defn ^{:stratum 2} key-custody
  "The owner-only key file."
  [_settings directory]
  {:make-target (partial key-files directory)})

(defn ^{:stratum 2} ledger-store
  "The journal ledger, which keeps every revision."
  [_settings directory]
  {:make-target (partial stored-in :store ledger-store/journal-ledger directory)})

(defn ^{:stratum 2} artifact-publication
  "Published artifacts in a directory, one create-only file each."
  [_settings directory]
  {:make-target (partial stored-in :storage artifact/directory-publication-storage directory)})

;------------------------------------------------------------------------------ Rich Comment
(comment ((:make-target (ledger-store {} "/tmp/hosting-target"))))
