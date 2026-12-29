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
(ns ai.miniforge.dag-executor.host-git-guard.encoding
  "How the host git guard reads config and refs, and how its reports show
   them. Config keys, values and ref names are bytes to git, in no
   particular encoding. A read runs git in the C locale and keeps each
   byte as one char (`read-options`), so names and values that differ in
   any byte stay different, and every comparison is on that form. A report
   shows each as UTF-8 text when its bytes are valid UTF-8, and otherwise
   with each byte above 0x7F written as `\\xHH` (`readable`)."
  (:require
   [clojure.java.shell :as shell])
  (:import
   [java.nio ByteBuffer CharBuffer]
   [java.nio.charset CodingErrorAction StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} read-encoding
  "How a read of config or refs decodes git's output: ISO-8859-1, one char
   per byte."
  "ISO-8859-1")

(defn ^{:stratum 0} utf-8-text
  "The text BYTES encode as UTF-8, or nil when they are not valid UTF-8."
  [^bytes bytes]
  (let [decoder (-> (.newDecoder StandardCharsets/UTF_8)
                    (.onMalformedInput CodingErrorAction/REPORT)
                    (.onUnmappableCharacter CodingErrorAction/REPORT))
        out     (CharBuffer/allocate (alength bytes))]
    (when-not (.isError (.decode decoder (ByteBuffer/wrap bytes) out true))
      (.flush decoder out)
      (str (.flip out)))))

(defn ^{:stratum 0} escaped-bytes
  "BYTES as text: each ASCII byte as its char, any other as `\\xHH`."
  [^bytes bytes]
  (->> bytes
       (map #(bit-and % 0xff))
       (map #(if (< % 0x80) (str (char %)) (format "\\x%02X" %)))
       (apply str)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read-options
  "The `shell/sh` options of a read of config or refs: the environment
   `shell/sh` would pass (`shell/*sh-env*`, else the JVM's) with LC_ALL
   set to C, so git matches a pattern against a key's bytes whatever they
   are, and output decoded with `read-encoding`."
  []
  [:env (assoc (into {} (or shell/*sh-env* (System/getenv))) "LC_ALL" "C")
   :out-enc read-encoding])

(defn ^{:stratum 1} readable
  "Text for S, a string read one char per byte: its bytes as UTF-8 text
   when they are valid UTF-8, else `escaped-bytes`. Any other value, such
   as the guard's valueless marker, is returned as it is."
  [s]
  (if (string? s)
    (let [bytes (.getBytes ^String s StandardCharsets/ISO_8859_1)]
      (or (utf-8-text bytes) (escaped-bytes bytes)))
    s))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} readable-report
  "REPORT, a `host-git-guard/drift` report or a recorded verdict, with the
   config keys, values and ref names git gave as `readable` text, for a
   message. Its repo path and reasons do not come from a read and stay as
   they are."
  [report]
  (letfn [(change [c]
            (-> c
                (update :config-key readable)
                (update :before (partial mapv readable))
                (update :after (partial mapv readable))))
          (rewind [r]
            (update r :ref readable))]
    (cond-> report
      (contains? report :redirect-drift) (update :redirect-drift (partial mapv change))
      (contains? report :command-drift)  (update :command-drift (partial mapv change))
      (contains? report :ref-rewinds)    (update :ref-rewinds (partial mapv rewind)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (readable "url.\u00c3\u00a9.insteadof")
  ;=> "url.é.insteadof"
  (readable "url.\u00ff.insteadof")
  ;=> "url.\\xFF.insteadof"
  :leave-this-here)
