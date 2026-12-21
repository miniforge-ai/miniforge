;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.anchored-probe-spec
  "Class-1 installed-process protocol; no workload command or optional budget."
  (:require [ai.miniforge.file-durability.lock-spec :as lock]
            [ai.miniforge.file-durability.peer-validation :as validation]
            [babashka.fs :as fs]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Text [:and :string [:fn #(not (str/blank? %))]])

(def ^{:stratum 0} Identity
  [:map {:closed true}
   [:storage/device-number [:int {:min 0}]]
   [:storage/inode [:int {:min 0}]]])

(def ^{:stratum 0} Budget
  [:map {:closed true}
   [:probe/timeout-ms lock/Milliseconds]
   [:probe/exit-timeout-ms lock/Milliseconds]])

(def ^{:stratum 0} unresolved-cleanup-status
  "Child exit status when a native peer's death is unconfirmed and its scratch was retained.
   Distinct from proven (0), unproven (1), launcher refusal (64) and signal deaths (128+n)."
  3)

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} WirePeer
  [:map {:closed true}
   [:peer/executable [:and Text [:fn fs/absolute?]]]
   [:peer/classpath [:and Text [:fn validation/absolute-classpath?]]]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Request
  [:map {:closed true}
   [:probe/identity Identity]
   [:probe/storage-profile {:optional true} :keyword]
   [:probe/peer WirePeer]
   [:probe/lock-limits lock/Limits]])

(comment Request)
