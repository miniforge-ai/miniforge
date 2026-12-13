;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-exchange
  "A single bounded exchange owns native admission, worker readiness, reply, and EOF."
  (:require [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.probe-deadline :as deadline]
            [ai.miniforge.file-durability.boundary.record-completion :as completion]
            [ai.miniforge.file-durability.boundary.record-frames :as frames]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [ai.miniforge.file-durability.record-spec :as spec]
            [ai.miniforge.file-durability.wire-text :as wire]
            [slingshot.slingshot :refer [try+]])
  (:import [java.nio.charset StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} send-request! [^Process child request]
  (with-open [output (.getOutputStream child)]
    (.write output (.getBytes ^String (wire/encode request) StandardCharsets/UTF_8))))

(defn- ^{:stratum 0} admitted? [until expected ^Process child]
  (let [input (.getInputStream child)
        observed (frames/identity! input)]
    (when (and (= expected observed) (deadline/live? until))
      (.write (.getOutputStream child) (int \1))
      (.flush (.getOutputStream child))
      (= :record/ready (some-> (frames/line! input spec/metadata-allowance-bytes) wire/decode)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exchange! [until observation request budget ^Process child]
  (let [expected (identity/value (:storage/device-number observation) (:storage/inode observation))]
    (when (and (admitted? until expected child) (deadline/live? until))
      (send-request! child request)
      (completion/receive! until child budget))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} await! [until observation request budget child]
  (let [pending (future-call (partial exchange! until observation request budget child))]
    (try+
      (or (deref pending (deadline/remaining-ms until) nil)
          (boundary/io-failure :record-operation (:storage/root observation)))
      (finally (future-cancel pending)))))

(comment (deadline/live? (System/nanoTime)))
