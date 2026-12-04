;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.retained-peer-host
  "Test-only parent barrier; the sibling runs the unmodified production entrypoint."
  (:require [ai.miniforge.file-durability.boundary.lock-probe :as locks]
            [ai.miniforge.file-durability.boundary.lock-protocol :as protocol]
            [ai.miniforge.file-durability.retained-peer-fixtures :as fixture]
            [ai.miniforge.file-durability.runtime-peer-fixtures :as peer]
            [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} await-after-barrier! [await! root marker until poll-ms]
  (let [observed (await! root marker until poll-ms)]
    (when (and observed (= :peer-excluded marker))
      (println fixture/ready-token)
      (flush)
      (assert (= fixture/proceed-token (read-line))))
    observed))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verified? [selected]
  (with-redefs [protocol/await? (partial await-after-barrier! protocol/await?)]
    (locks/check! (fs/path ".") (update selected :peer/executable io/file) peer/limits)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} -main [encoded]
  (let [verified (verified? (edn/read-string encoded))]
    (shutdown-agents)
    (System/exit (if verified 0 1))))

(comment fixture/ready-token)
