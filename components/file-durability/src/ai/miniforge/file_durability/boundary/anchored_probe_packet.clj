;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.anchored-probe-packet
  "Preserve host-selected peer paths and lossless transport across a cwd change."
  (:require [ai.miniforge.file-durability.boundary.probe-runtime :as runtime])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} wire-peer [peer]
  (let [executable (.getAbsolutePath ^File (:peer/executable peer))
        paths (runtime/absolute-classpath (:peer/classpath peer))]
    (assoc peer :peer/executable executable :peer/classpath paths)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} text [expected peer limits]
  (let [native-peer (wire-peer peer)
        request {:probe/identity expected
                 :probe/peer native-peer
                 :probe/lock-limits limits}]
    (binding [*print-length* nil *print-level* nil *print-dup* false
              *print-readably* true *print-meta* false *print-namespace-maps* false]
      (pr-str request))))

(comment (runtime/absolute-classpath "."))
