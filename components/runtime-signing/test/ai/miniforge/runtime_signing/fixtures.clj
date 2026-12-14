;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.fixtures
  "Key files for tests."
  (:require
   [clojure.java.io :as io])
  (:import
   [java.nio.file Files LinkOption]
   [java.nio.file.attribute FileAttribute PosixFilePermissions]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} key-file
  "A key file path in a new directory. Nothing is there yet."
  []
  (io/file (.toFile (Files/createTempDirectory "signing" (into-array FileAttribute [])))
           "keys" "runtime-signing.key"))

(defn ^{:stratum 0} mode [file]
  (PosixFilePermissions/toString
   (Files/getPosixFilePermissions (.toPath (io/file file))
                                  (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))))

(comment
  (mode (key-file)))
