;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-fixtures
  "Shared by the publication tests: a directory to publish to."
  (:require [clojure.java.io :as io])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} with-directory
  "Call `f` with the canonical path of a new directory, then delete it."
  [f]
  (let [root (.getCanonicalFile (.toFile (Files/createTempDirectory "artifact-publication-"
                                                                    (make-array FileAttribute 0))))]
    (try (f (.getPath root))
         (finally (run! io/delete-file (reverse (file-seq root)))))))
