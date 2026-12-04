;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.retained-peer-swap-fixtures
  (:require [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.retained-peer-fixtures :as fixture]
            [babashka.fs :as fs]
            [clojure.test :refer [is]])
  (:import [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} root-name
  "The host and sibling start in this protected directory before the controlled swap."
  "candidate-λ")

(def ^{:stratum 0 :private true} retained-name
  "Preserve the original inode while a new directory takes its advertised pathname."
  "retained")

(defn- ^{:stratum 0} replace-and-complete! [root retained ^Process child]
  (fs/move root retained)
  (durability/prepare-protected-directory! (fs/file root))
  (fixture/resume! child)
  (is (.waitFor child fixture/timeout-ms TimeUnit/MILLISECONDS))
  (is (zero? (.exitValue child)))
  (is (empty? (fs/list-dir root)))
  (is (empty? (fs/list-dir retained))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify-hot-peer! [root retained child ready]
  (let [observed (deref ready fixture/timeout-ms :timeout)]
    (is (= fixture/ready-token observed))
    (when (= fixture/ready-token observed)
      (replace-and-complete! root retained child))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verify! [parent]
  (let [root (durability/prepare-protected-directory! (fs/file parent root-name))
        retained (fs/path parent retained-name)]
    (fixture/call! root (partial verify-hot-peer! root retained))))

(comment root-name)
