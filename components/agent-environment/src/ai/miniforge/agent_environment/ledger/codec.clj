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
(ns ai.miniforge.agent-environment.ledger.codec
  "The EDN codec the durable ledger's files share, record files and
   ledger exports alike. It writes Instants under `#mf/instant` and reads
   that tag back as an Instant: `#inst` reads back as a Date, which would
   make every stored request look changed after a restart."
  (:require
   [ai.miniforge.agent-environment.ledger.printing :as printing]
   [clojure.edn :as edn]
   [clojure.walk :as walk])
  (:import
   [java.io PushbackReader StringReader]
   [java.nio CharBuffer]
   [java.nio.charset CodingErrorAction StandardCharsets]
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} parse-instant [s] (Instant/parse s))

(defn- ^{:stratum 0} tagged
  [x]
  (if (instance? Instant x) (tagged-literal 'mf/instant (str x)) x))

(defn- ^{:stratum 0} utf8-bytes
  "`text` as UTF-8, throwing rather than writing `?` for a character that
   has no UTF-8 form, such as an unpaired surrogate."
  ^bytes [^String text]
  (let [encoder (-> StandardCharsets/UTF_8 .newEncoder
                    (.onMalformedInput CodingErrorAction/REPORT)
                    (.onUnmappableCharacter CodingErrorAction/REPORT))
        encoded (.encode encoder (CharBuffer/wrap text))
        out (byte-array (.remaining encoded))]
    (.get encoded out)
    out))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1 :private true} readers {'mf/instant parse-instant})

(defn ^{:stratum 1} encode
  "`x` as UTF-8 EDN bytes, whatever printer settings the caller has bound."
  ^bytes [x]
  (utf8-bytes (printing/plain-pr-str (walk/postwalk tagged x))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-values
  "The first EDN value in `text` and, when anything follows it, the next
   one: a one-element vector means `text` holds exactly that value, and an
   empty one that it holds none. Malformed EDN throws to the caller's I/O
   boundary."
  [text]
  (with-open [reader (PushbackReader. (StringReader. text))]
    (let [eof (Object.)
          options {:eof eof :readers readers}]
      (into [] (comp (take 2) (take-while #(not (identical? eof %))))
            (repeatedly #(edn/read options reader))))))
