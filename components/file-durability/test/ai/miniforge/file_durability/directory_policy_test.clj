;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.directory-policy-test
  (:require [ai.miniforge.file-durability.boundary.directory-policy :as policy]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.boundary.macos-acl :as acl]
            [ai.miniforge.file-durability.interface :as durability]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} root-account
  "Exercise coincident current-user and trusted-root identities without duplicate keys."
  "root")

(deftest ^{:stratum 0} private-directory-requires-protected-ancestry-and-acl-check
  (fs/with-temp-dir [dir {}]
    (let [root (fs/real-path dir)
          child (fs/create-dir (fs/path root "runtime") {:posix-file-permissions "rwx------"})
          owner (:owner (fs/read-attributes root "posix:*"))
          check! #(durability/private-directory! (fs/file child) owner)
          queried (atom [])]
      (is (= child (check!)))
      (with-redefs [acl/check! (fn [path] (swap! queried conj path) (throw (java.io.IOException.)))]
        (is (anomaly/anomaly? (check!)))
        (is (= [child] @queried)))
      (fs/set-posix-file-permissions root "rwxrwx---")
      (is (anomaly/anomaly? (check!))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} root-identity-does-not-create-duplicate-owner-errors
  (let [original (System/getProperty "user.name")]
    (try
      (System/setProperty "user.name" root-account)
      (is (true? (#'policy/trusted-owner? root-account)))
      (finally
        (if original (System/setProperty "user.name" original) (System/clearProperty "user.name"))))))

(comment ::directory-owner-policy)
