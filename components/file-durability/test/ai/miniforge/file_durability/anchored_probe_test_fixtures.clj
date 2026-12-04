;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.anchored-probe-test-fixtures
  (:require [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [ai.miniforge.file-durability.boundary.anchored-probe-packet :as packet]
            [ai.miniforge.file-durability.runtime-peer-fixtures :as runtime]
            [clojure.edn :as edn]
            [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} profile
  "Select test evidence only on the owning OS; unsupported hosts cannot qualify."
  (case (System/getProperty "os.name")
    "Mac OS X" :macos-apfs-internal
    "Linux" :linux-block-posix
    :unsupported))

(def ^{:stratum 0} ^:private peer-name
  "An absolute typed transport value, never an executable launched by unit tests."
  "peer-not-launched")

(defn ^{:stratum 0} budget [timeout-ms exit-ms]
  {:probe/timeout-ms timeout-ms
   :probe/exit-timeout-ms exit-ms})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} peer []
  (let [classpath (System/getProperty "user.dir")
        executable (fs/file classpath peer-name)]
    {:peer/executable executable
     :peer/classpath classpath}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} request []
  (let [expected (identity/value 0 1)
        selected (peer)]
    (edn/read-string (packet/text expected selected runtime/limits))))

(defn ^{:stratum 2} qualification-request []
  (let [expected (identity/value 0 1)
        selected (peer)]
    (edn/read-string (packet/qualification-text profile expected selected runtime/limits))))

(comment (budget 1 1))
