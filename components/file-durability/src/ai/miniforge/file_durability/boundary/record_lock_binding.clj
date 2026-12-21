;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.boundary.record-lock-binding
  "Retain the original lock identity separately from the replaceable pathname.
   Only the first publisher for an unreserved UUID may create this receipt."
  (:require [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.descriptor-receipt :as receipt]
            [ai.miniforge.file-durability.boundary.record-file :as file]
            [ai.miniforge.file-durability.record-layout :as layout]
            [clojure.java.io :as io])
  (:import [java.nio.file Files LinkOption OpenOption]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} receipt-file [path]
  (io/file (str path layout/lock-identity-suffix)))

(def ^{:stratum 0 :private true} no-links
  (into-array OpenOption [LinkOption/NOFOLLOW_LINKS]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} require-match! [path expected]
  (let [target (file/protected! (receipt-file path))
        stream (Files/newInputStream (.toPath ^java.io.File target) no-links)
        stored (receipt/decode (receipt/read! stream))]
    (when-not (and stored (= expected stored)) (boundary/refuse-directory! target))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verify-worker! [id path expected operation]
  (let [target (receipt-file path)
        record (layout/record-file id)
        ;; Check the reservation before the receipt. A concurrent first writer
        ;; publishes its receipt first; it must never look like a legacy run.
        fresh? (file/absent? (.getParentFile ^java.io.File record))]
    (cond
      (not (file/absent? target))
      (require-match! path expected)

      (= :compare-bound operation)
      (boundary/refuse-directory! path)

      ;; Legacy records can be inspected and fenced by the host's stop CAS.
      ;; Never turn an existing reservation into a trusted launch binding.
      (and (= :reserve operation) (not (file/absent? record)))
      (boundary/refuse-directory! path)

      (and fresh? (not= :read operation))
      (file/write! target (receipt/encode expected) false))))

(comment layout/lock-identity-suffix)
