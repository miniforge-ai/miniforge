;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.store-path
  "Reject linked filesystem components before authority I/O."
  (:require [clojure.java.io :as io])
  (:import [java.io File]
           [java.nio.file Files LinkOption]
           [java.nio.file.attribute BasicFileAttributes]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} model-effect-directory [{:store/keys [directory]}]
  (when directory (str (io/file directory "grants" "model-effects"))))

(defn ^{:stratum 0} model-control-directory [{:store/keys [directory]}]
  (when directory (str (io/file directory "grants" "model-controls"))))

(defn ^{:stratum 0} admission-lock [dir id]
  (io/file dir "grants" (str id ".admission.lock")))

(def ^{:stratum 0} no-follow-options (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))

(defn- ^{:stratum 0} parent [^File file] (.getParentFile file))

(defn- ^{:stratum 0} linked? [^File file] (Files/isSymbolicLink (.toPath file)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} file-identity [^File file directory?]
  (try
    (let [^BasicFileAttributes attrs (Files/readAttributes (.toPath file) BasicFileAttributes no-follow-options)]
      (when (if directory? (.isDirectory attrs) (.isRegularFile attrs))
        (some-> (.fileKey attrs) str)))
    (catch Exception _ nil)))

(defn ^{:stratum 1} safe?
  [^File file]
  (and (or (Files/notExists (.toPath file) no-follow-options)
           (Files/isRegularFile (.toPath file) no-follow-options))
       (not-any? linked? (take-while some? (iterate parent (.getAbsoluteFile file))))))

(comment
  (safe? (File. "/private/tmp/example")))
