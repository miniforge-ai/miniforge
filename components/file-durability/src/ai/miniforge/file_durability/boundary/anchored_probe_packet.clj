;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.anchored-probe-packet
  "Preserve host-selected peer paths and lossless transport across a cwd change."
  (:require [ai.miniforge.file-durability.boundary.probe-runtime :as runtime]
            [ai.miniforge.file-durability.wire-text :as wire])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} wire-peer [peer]
  (let [executable (.getAbsolutePath ^File (:peer/executable peer))
        paths (runtime/absolute-classpath (:peer/classpath peer))]
    (assoc peer :peer/executable executable :peer/classpath paths)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} request [expected peer limits]
  {:probe/identity expected
   :probe/peer (wire-peer peer)
   :probe/lock-limits limits})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} text [expected peer limits]
  (wire/encode (request expected peer limits)))

(defn ^{:stratum 2} qualification-text [profile expected peer limits]
  (-> (request expected peer limits)
      (assoc :probe/storage-profile profile)
      wire/encode))

(comment (runtime/absolute-classpath "."))
