;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-directory-conformance-test
  "Integration: the publication directory passes the publication storage
   fixture. The fixture forces a 16 MiB record to disk."
  (:require
   [ai.miniforge.artifact.interface :as artifact]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} passed
  "The checks the directory passes: each but the one that needs another
   identity, as this test has only one."
  #{:check/unstored-record-absent :check/records-read-back :check/rewrite-refused
    :check/one-creator-wins :check/records-survive-a-restart :check/cut-off-storage-is-an-anomaly})

(defn- ^{:stratum 0} cut-off!
  "Replace `directory` with a file, so no storage over it reaches its
   records."
  [directory]
  (fs/delete-tree directory)
  (spit directory ""))

(defn- ^{:stratum 0} by-outcome
  "The ids of `results`, grouped by outcome."
  [results]
  (update-vals (group-by :check/outcome results) #(set (map :check/id %))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} directory-target
  "A target over a new directory in `root` that a file replaces when cut off."
  [root]
  (let [directory (io/file root (str (random-uuid)))
        open #(artifact/directory-publication-storage (.getPath directory))]
    (.mkdir directory)
    {:storage (open)
     :reopen open
     :disconnect! (partial cut-off! directory)}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} the-publication-directory-passes-each-check-it-can-run-test
  (let [root (.getCanonicalFile (.toFile (Files/createTempDirectory "publication-conformance" (into-array FileAttribute []))))]
    (try
      (let [results (artifact/run-publication-conformance {:make-target #(directory-target root)})]
        (testing "given a directory → it passes each check but the one that needs another identity, which is unrun"
          (is (= {:check/passed passed :check/unrun #{:check/write-refused-to-others}} (by-outcome results)))))
      (finally (fs/delete-tree root)))))
