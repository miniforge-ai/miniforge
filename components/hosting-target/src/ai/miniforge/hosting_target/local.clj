;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.local
  "Miniforge's own local adapters, as a target file names them. Each
   function takes the adapter's settings and an empty directory that lasts
   for the run, and returns the options its need's fixture takes."
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} adapters-namespace
  "The namespace whose adapters are miniforge's own."
  (namespace ::adapter))

(defn ^{:stratum 0} key-custody
  "The owner-only key file. Nothing here can try it as another user of the
   machine, so it supplies no `:export!` or `:sign-as-other!`."
  [_settings directory]
  {:make-target (fn []
                  (let [folder (fs/create-temp-dir {:dir directory})
                        custody (fn [file-name] #(signing/file-custody (fs/file folder file-name)))]
                    {:open (custody "key") :open-other (custody "other-key")}))})
