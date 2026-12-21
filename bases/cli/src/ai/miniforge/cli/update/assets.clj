;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.cli.update.assets
  "Pure helpers for a direct install's update: where a release's jar and
   its checksum download from, the digest a `.sha256` file publishes, and
   the paths kept beside the jar during and after an update.

   Layer 0: asset URLs, the published digest, the paths beside the jar
   Layer 1: the download plan for one asset"
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} asset-url
  "The download URL of the asset named `asset-name` in a GitHub release
   map, or nil when the release has no such asset."
  [release asset-name]
  (->> (:assets release)
       (filter #(= asset-name (:name %)))
       first
       :browser_download_url))

(defn ^{:stratum 0} published-sha256
  "The lower-cased hex digest that opens a `.sha256` file's text (the
   `shasum -a 256` format, digest then file name), or nil when there is
   none."
  [text]
  (some->> text str/trim (re-find #"^[0-9a-fA-F]{64}(?=\s|$)") str/lower-case))

(defn ^{:stratum 0} previous-jar
  "Where an update keeps the jar it replaced, for `mf update --rollback`."
  [jar]
  (str jar ".previous"))

(defn ^{:stratum 0} staged-jar
  "Where an update downloads the new jar before checking it. Beside the
   jar, so the final move stays on one filesystem and is atomic."
  [jar]
  (str jar ".download"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} download-plan
  "The jar and checksum URLs for `asset-name` in `release`, or nil when the
   release lacks either one."
  [release asset-name]
  (let [jar-url    (asset-url release asset-name)
        sha256-url (asset-url release (str asset-name ".sha256"))]
    (when (and jar-url sha256-url)
      {:jar-url jar-url :sha256-url sha256-url})))

(comment
  (published-sha256 "0123  miniforge-linux-x86_64")
  (download-plan {:assets []} "miniforge-linux-x86_64"))
