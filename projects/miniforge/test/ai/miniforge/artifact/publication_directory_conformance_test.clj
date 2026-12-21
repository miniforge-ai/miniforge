;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-directory-conformance-test
  "Integration: the publication directory passes the publication storage
   fixture. The fixture forces a 16 MiB record to disk."
  (:require
   [ai.miniforge.artifact.interface :as artifact]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} delete-tree! [directory]
  (run! io/delete-file (reverse (file-seq directory))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} directory-target
  "A target over a new directory in `root` that a file replaces when cut off."
  [root]
  (let [directory (io/file root (str (random-uuid)))
        open #(artifact/directory-publication-storage (.getPath directory))]
    (.mkdir directory)
    {:storage (open)
     :reopen open
     :disconnect! #(do (delete-tree! directory) (spit directory ""))}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} the-publication-directory-passes-every-check-test
  (let [root (.getCanonicalFile (.toFile (Files/createTempDirectory "publication-conformance" (into-array FileAttribute []))))]
    (try
      (let [results (artifact/run-publication-conformance {:make-target #(directory-target root)})]
        (is (= 7 (count results)))
        (testing "the check that needs another identity is unrun, as this test has only one"
          (is (= [{:check/id :check/write-refused-to-others :check/outcome :check/unrun :check/detail {}}]
                 (remove (comp #{:check/passed} :check/outcome) results)))))
      (finally (delete-tree! root)))))
