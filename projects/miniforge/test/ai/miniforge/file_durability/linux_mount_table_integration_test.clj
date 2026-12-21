;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.linux-mount-table-integration-test
  (:require [ai.miniforge.file-durability.boundary.linux-mount-table :as table]
            [ai.miniforge.file-durability.publication-support :as support]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} fixture-name
  "Only this disposable file substitutes for the fixed process-kernel table."
  "mountinfo")

(def ^{:stratum 0 :private true} fixture-contents
  "A kernel-shaped UTF-8 mount row; the reader must not change native path bytes."
  "36 35 8:0 / /λ rw - xfs /dev/root rw\n")

(deftest ^{:stratum 0 :integration true} test-kernel-mount-table-reads-without-buffered-stream-availability
  (when (= "Linux" (System/getProperty "os.name"))
    (let [actual (table/read!)]
      (is (not (str/blank? actual)))
      (is (str/includes? actual " - ")))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify-reader! [root]
  (let [file (fs/file root fixture-name)
        location (ns-resolve 'ai.miniforge.file-durability.boundary.linux-mount-table 'mount-table)]
    (spit file fixture-contents)
    (with-redefs-fn {location (str file)}
      #(is (= fixture-contents (table/read!))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-native-table-reader-preserves-kernel-utf8-content
  (support/with-root verify-reader!))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.linux-mount-table-integration-test))
