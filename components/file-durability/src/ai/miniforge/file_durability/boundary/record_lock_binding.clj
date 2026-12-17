;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.boundary.record-lock-binding
  "Retain the original lock identity separately from the replaceable pathname.
   Only a publication worker reserving a new UUID may create this receipt."
  (:require [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.descriptor-receipt :as receipt]
            [ai.miniforge.file-durability.boundary.record-file :as file]
            [ai.miniforge.file-durability.record-layout :as layout]
            [clojure.java.io :as io])
  (:import [java.nio.file Files LinkOption OpenOption]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} binding-suffix ".identity")

(def ^{:stratum 0 :private true} no-links
  (into-array OpenOption [LinkOption/NOFOLLOW_LINKS]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check! [target expected]
  (file/protected! target)
  (let [stream (Files/newInputStream (.toPath ^java.io.File target) no-links)
        stored (receipt/decode (receipt/read! stream))]
    (when-not (and stored (= expected stored)) (boundary/refuse-directory! target))))

(defn ^{:stratum 1} receipt-file [path]
  (io/file (str path binding-suffix)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} require-match! [path expected]
  (check! (receipt-file path) expected))

(defn ^{:stratum 2} verify-worker! [id path expected operation]
  (let [target (receipt-file path)
        record (layout/record-file id)
        ;; Check the reservation before the receipt. A concurrent first writer
        ;; publishes its receipt first; it must never look like a legacy run.
        fresh? (file/absent? (.getParentFile ^java.io.File record))]
    (cond
      (not (file/absent? target))
      (check! target expected)

      (= :compare-bound operation)
      (boundary/refuse-directory! path)

      ;; Legacy records can be inspected and fenced by the host's stop CAS.
      ;; Never turn an existing reservation into a trusted launch binding.
      (and (= :reserve operation) (not (file/absent? record)))
      (boundary/refuse-directory! path)

      (and fresh? (not= :read operation))
      (file/write! target (receipt/encode expected) false))))

(comment binding-suffix)
