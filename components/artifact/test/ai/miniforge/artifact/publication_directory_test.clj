;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.publication-directory-test
  "What the directory adapter of the publication storage port answers."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.artifact.interface.protocols.publication-storage :as storage]
            [ai.miniforge.artifact.publication-files :as files]
            [ai.miniforge.artifact.publication-fixtures :refer [with-directory]]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import [java.io File]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} a-record-is-created-once-test
  (with-directory
    (fn [directory]
      (let [target (artifact/directory-publication-storage directory) id (random-uuid)]
        (is (= :created (storage/create-record! target id (byte-array [1 2 3]))))
        (is (= :exists (storage/create-record! target id (byte-array [4]))))
        (is (= [1 2 3] (vec (storage/read-record target id))))
        (is (= [id] (storage/record-ids target)))))))

(deftest ^{:stratum 0} an-unsafe-directory-refuses-each-operation-test
  (let [target (artifact/directory-publication-storage "relative") id (random-uuid)]
    (is (= :invalid-input (:anomaly/type (storage/create-record! target id (byte-array 1)))))
    (is (= :invalid-input (:anomaly/type (storage/read-record target id))))
    (is (= :fault (:anomaly/type (storage/record-ids target))))))

(deftest ^{:stratum 0} a-link-where-a-record-belongs-is-a-fault-test
  (with-directory
    (fn [directory]
      (let [target (artifact/directory-publication-storage directory)
            id (random-uuid)
            outside (io/file directory "outside")]
        (spit outside "untouched")
        (Files/createSymbolicLink (.toPath (files/target directory id)) (.toPath outside)
                                  (make-array FileAttribute 0))
        (is (= :fault (:anomaly/type (storage/create-record! target id (byte-array 1)))))
        (is (= :fault (:anomaly/type (storage/read-record target id))))))))

(deftest ^{:stratum 0} a-record-file-that-names-no-id-is-never-skipped-test
  (with-directory
    (fn [directory]
      (let [target (artifact/directory-publication-storage directory)
            id (random-uuid)
            misnamed (io/file directory (str "not-an-id" files/record-suffix))
            ^File record-file (files/target directory id)]
        (spit misnamed "")
        (is (anomaly/anomaly? (storage/record-ids target)))
        (io/delete-file misnamed)
        (testing "given an id not written the way the adapter writes it"
          (spit (io/file directory (str/replace (.getName record-file) (str id) "1-1-1-1-1")) "")
          (is (anomaly/anomaly? (storage/record-ids target))))))))
