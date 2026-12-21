;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.ancestry
  "Keep cwd-relative confirmation distinct from ordinary absolute ancestry forcing."
  (:require [ai.miniforge.file-durability.channel :as channel])
  (:import [java.io File]
           [java.nio.file StandardOpenOption]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private current-directory
  "A bare relative filename belongs to the descriptor-selected cwd."
  (File. "."))

(defn- ^{:stratum 0} parent-file [^File file] (.getParentFile file))

(defn- ^{:stratum 0} absolute-parent [^File file] (.getParentFile (.getAbsoluteFile file)))

(defn- ^{:stratum 0} force-directory! [directory]
  (with-open [channel (channel/open! directory [StandardOpenOption/READ])]
    (channel/force! channel)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} relative-parent [file] (or (parent-file file) current-directory))

(defn- ^{:stratum 1} force-chain! [directory]
  (doseq [parent (take-while some? (iterate parent-file directory))]
    (force-directory! parent)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} sync! [^File directory]
  (force-chain! (.getAbsoluteFile directory)))

(defn ^{:stratum 2} sync-relative! [directory]
  (force-chain! directory))

(defn ^{:stratum 2} absolute-publication! [file] (force-chain! (absolute-parent file)))

(defn ^{:stratum 2} relative-publication! [file] (force-chain! (relative-parent file)))

(comment (relative-parent (File. "candidate")))
