;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.root-access-test
  (:require [ai.miniforge.file-durability.boundary.macos-acl :as acl]
            [ai.miniforge.file-durability.boundary.root-access :as access]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} replace-after-query! [observed replacement path]
  (reset! observed replacement)
  path)

(defn- ^{:stratum 0} observed-identity [observed _path] @observed)

(deftest ^{:stratum 0} test-unchanged-post-query-identity-preserves-the-queried-path
  (let [path (fs/path "candidate")
        expected (identity/value 1 2)]
    (with-redefs [acl/check! clojure.core/identity
                  identity/read-identity (constantly expected)]
      (is (= path (access/checked! expected path))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-replacement-during-access-query-cannot-attest-the-original-inode
  (let [path (fs/path "candidate")
        expected (identity/value 1 2)
        replacement (identity/value 1 3)
        observed (atom expected)]
    (with-redefs [acl/check! (partial replace-after-query! observed replacement)
                  identity/read-identity (partial observed-identity observed)]
      (is (nil? (access/checked! expected path)))
      (is (= replacement @observed)))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.root-access-test))
