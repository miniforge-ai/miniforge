;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.local
  "Miniforge's own local adapters, as a target file names them. Each
   function takes the adapter's settings and an empty directory of its own
   that lasts for the run, and returns the options its need's fixture takes."
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} adapters-namespace
  "The namespace whose adapters are miniforge's own."
  (namespace ::adapter))

(defn- ^{:stratum 0} custody-in
  "A function that opens the key custody of `file-name` under `folder`."
  [folder file-name]
  #(signing/file-custody (fs/file folder file-name)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} key-files
  "A key custody target over two key files in a new folder under
   `directory`."
  [directory]
  (let [folder (fs/create-temp-dir {:dir directory})
        open (custody-in folder "key")
        open-other (custody-in folder "other-key")]
    {:open open :open-other open-other}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} key-custody
  "The owner-only key file. Nothing here can try it as another user of the
   machine, so it supplies no `:export!` or `:sign-as-other!`."
  [_settings directory]
  {:make-target (partial key-files directory)})
