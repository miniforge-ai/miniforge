;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-protocol
  (:require [ai.miniforge.file-durability.record-reply :as reply]
            [ai.miniforge.file-durability.wire-text :as wire]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} refused-exit 64)

(def ^{:stratum 0} interrupted-exit 130)

(defn ^{:stratum 0} emit! [value]
  (println (wire/encode value))
  (flush))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} ready! [] (emit! :record/ready))

(defn ^{:stratum 1} refused! []
  (emit! (reply/snapshot :refused nil))
  refused-exit)

(comment refused-exit)
