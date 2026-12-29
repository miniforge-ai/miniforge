;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.cli.update.install
  "The I/O behind `mf update`: read the latest release from GitHub, run a
   package manager, and replace a direct install's jar once the download
   matches its published sha256, keeping the old jar for a rollback.

   Layer 0: the release lookup, downloads, digests, commands, rollback
   Layer 1: replacing the jar"
  (:require [ai.miniforge.cli.update.assets :as assets]
            [babashka.fs :as fs]
            [babashka.http-client :as http]
            [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} latest-release-url
  "GitHub's latest published (not draft, not prerelease) release."
  "https://api.github.com/repos/miniforge-ai/miniforge/releases/latest")

(def ^{:stratum 0} download-timeout-ms
  "How long `mf update` waits for GitHub to start answering."
  30000)

(defn ^{:stratum 0} fetch-latest-release
  "The latest release as a map with keyword keys, or nil when GitHub
   cannot be reached or does not answer 200 within `timeout-ms`. A failed
   lookup is never an error: the caller says it could not check."
  ([] (fetch-latest-release download-timeout-ms))
  ([timeout-ms]
   (try
     (let [{:keys [status body]} (http/get latest-release-url
                                           {:timeout timeout-ms
                                            :throw false
                                            :headers {"Accept" "application/vnd.github+json"}})]
       (when (= 200 status)
         (json/parse-string body true)))
     (catch Exception _ nil))))

(defn ^{:stratum 0} download!
  "Write what `url` returns to the file `dest`. Throws when the request
   fails or answers with an error status."
  [url dest]
  (let [{:keys [body]} (http/get url {:as :stream :timeout download-timeout-ms})]
    (with-open [in body]
      (io/copy in (io/file dest)))))

(defn ^{:stratum 0} sha256-hex
  "The lower-case hex SHA-256 digest of the file at `path`."
  [path]
  (let [digest (java.security.MessageDigest/getInstance "SHA-256")
        buffer (byte-array 65536)]
    (with-open [in (io/input-stream (io/file path))]
      (loop [n (.read in buffer)]
        (when (pos? n)
          (.update digest buffer 0 n)
          (recur (.read in buffer)))))
    (apply str (map #(format "%02x" %) (.digest digest)))))

(defn ^{:stratum 0} run-command!
  "Run `command` (a vector of strings) on the user's terminal and return
   its exit code, or 127 when the program is not installed."
  [command]
  (try
    (:exit @(process/process command {:inherit true}))
    (catch java.io.IOException _ 127)))

(defn ^{:stratum 0} rollback!
  "Move the jar the last update replaced back over `jar`. Returns
   :rolled-back, or :no-previous when no update has kept one."
  [jar]
  (let [previous (assets/previous-jar jar)]
    (if (fs/exists? previous)
      (do (fs/move previous jar {:replace-existing true :atomic-move true})
          :rolled-back)
      :no-previous)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} replace-jar!
  "Download `plan`'s jar and checksum beside `jar`. When the jar matches
   the checksum, keep the current jar as the previous one and move the new
   jar into place; return :updated. Otherwise return :checksum-mismatch and
   leave `jar` as it was. The downloads are removed either way."
  [jar {:keys [jar-url sha256-url]}]
  (let [staged      (assets/staged-jar jar)
        sha256-file (str staged ".sha256")]
    (try
      (download! sha256-url sha256-file)
      (download! jar-url staged)
      (if (= (assets/published-sha256 (slurp sha256-file)) (sha256-hex staged))
        (do (fs/copy jar (assets/previous-jar jar) {:replace-existing true})
            (fs/move staged jar {:replace-existing true :atomic-move true})
            :updated)
        :checksum-mismatch)
      (finally
        (fs/delete-if-exists staged)
        (fs/delete-if-exists sha256-file)))))

(comment
  (some-> (fetch-latest-release 3000) :tag_name)
  (sha256-hex "deps.edn"))
