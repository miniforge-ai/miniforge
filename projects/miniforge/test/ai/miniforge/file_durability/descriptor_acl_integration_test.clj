;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.descriptor-acl-integration-test
  (:require [ai.miniforge.file-durability.boundary.macos-acl :as acl]
            [ai.miniforge.file-durability.descriptor-acl-fixtures :as fixture]
            [ai.miniforge.file-durability.publication-support :as support]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]])
  (:import [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} verify! [scenario parent]
  (let [child (fixture/start! parent scenario)]
    (try+
      (is (.waitFor ^Process child fixture/timeout-ms TimeUnit/MILLISECONDS))
      (is (= (:acl/expected scenario) (.exitValue ^Process child)))
      (finally (fixture/close! parent child)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-held-grant-acl-cannot-hide-behind-a-safe-replacement
  (when (acl/macos?)
    (support/with-root (partial verify! (fixture/scenario "held" fixture/descriptor-mode 1)))
    (support/with-root (partial verify! (fixture/scenario "held" fixture/path-mode 0)))))

(deftest ^{:stratum 1 :integration true} test-replacement-acl-does-not-describe-the-safe-held-inode
  (when (acl/macos?)
    (support/with-root (partial verify! (fixture/scenario "replacement" fixture/descriptor-mode 0)))
    (support/with-root (partial verify! (fixture/scenario "replacement" fixture/path-mode 1)))))

(deftest ^{:stratum 1 :integration true} test-held-deny-only-and-absent-acls-remain-supported
  (when (acl/macos?)
    (doseq [owner ["denied" "absent"]]
      (support/with-root (partial verify! (fixture/scenario owner fixture/descriptor-mode 0))))))

(deftest ^{:stratum 1 :integration true} test-unknown-metadata-selector-refuses
  (when (acl/macos?)
    (support/with-root (partial verify! (fixture/scenario "absent" "--unknown" 1)))))

(deftest ^{:stratum 1 :integration true} test-held-directory-acl-is-not-replaced-by-path-metadata
  (when (acl/macos?)
    (doseq [[owner expected] [["held" 1] ["replacement" 0]]]
      (support/with-root
        (partial verify! (fixture/scenario owner fixture/descriptor-mode expected :directory fixture/held-descriptor))))))

(deftest ^{:stratum 1 :integration true} test-invalid-or-unopened-descriptors-refuse
  (when (acl/macos?)
    (doseq [subject ["-1" "1.5" "1e0" "" "2147483648" "2147483647"]]
      (support/with-root
        (partial verify! (fixture/scenario "absent" fixture/descriptor-mode 1 :file subject))))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.descriptor-acl-integration-test))
