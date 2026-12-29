;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns catalog-search
  "Prepare and exercise the worker's search tool before any credentials arrive."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [catalog-policy :as policy]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} executable
  "The context server resolves this name on PATH, including in the agent subprocess."
  "rg")

(defn ^{:stratum 0} download! [{:keys [url max-bytes]} archive]
  (p/shell "curl" "--fail" "--silent" "--show-error" "--location" "--proto" "=https"
           "--max-filesize" (str max-bytes) "--output" (str archive) url))

(defn ^{:stratum 0} unpack! [{:keys [sha256 member max-bytes]} archive directory]
  (policy/require! (<= 1 (fs/size archive) max-bytes) :ripgrep-size)
  (let [result (p/shell {:out :string} "sha256sum" (str archive))
        actual (first (str/split (:out result) #"\s+"))]
    (policy/require! (= sha256 actual) :ripgrep-checksum)
    (p/shell "tar" "-xzf" (str archive) "-C" (str directory) "--strip-components=1" member)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} verify! [root installed]
  ;; A version check alone misses broken path encodings in the worker locale.
  (let [sample "café"
        file (fs/path root sample)
        charset (str/trim (:out (p/shell {:out :string} "locale" "charmap")))]
    (policy/require! (= (.name java.nio.charset.StandardCharsets/UTF_8) charset) :worker-charset)
    (policy/require! (= installed (fs/which executable)) :ripgrep-path)
    (spit (str file) sample)
    (p/shell executable "--fixed-strings" "--quiet" "--" sample (str file))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} prepare! [tool prefix]
  ;; The npm bin directory persists in the disposable job across fresh containers.
  (policy/require! (and prefix (fs/absolute? prefix)) :worker-prefix)
  (let [directory (fs/path prefix "bin")]
    (fs/with-temp-dir [root {}]
      (let [archive (fs/create-temp-file {:dir root})]
        (download! tool archive)
        (unpack! tool archive directory)
        (verify! root (fs/path directory executable))))))
