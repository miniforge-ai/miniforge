;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-exchange
  "Gate the request on bounded worker readiness; never renew a deadline after submission."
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

(defn- ^{:stratum 0} bounded! [until operation]
  (let [pending (future-call operation)]
    (try+
      (deref pending (deadline/remaining-ms until) nil)
      (finally (future-cancel pending)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exchange! [until request budget child]
  (when (deadline/live? until)
    (send-request! child request)
    (completion/receive! until child budget)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} await! [until observation ready! budget child]
  (let [expected (identity/value (:storage/device-number observation) (:storage/inode observation))
        failure (delay (boundary/io-failure :record-operation (:storage/root observation)))]
    (if (and (bounded! until (partial admitted? until expected child))
             (deadline/live? until))
      (let [end (if (:record/startup-timeout-ms budget)
                  (deadline/after-ms (:record/timeout-ms budget))
                  until)]
        (ready! (fn [request]
                  (or (bounded! end (partial exchange! end request budget child))
                      (force failure)))))
      (force failure))))

(comment (deadline/live? (System/nanoTime)))
