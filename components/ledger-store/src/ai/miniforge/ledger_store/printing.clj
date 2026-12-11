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
(ns ai.miniforge.ledger-store.printing
  "Printing that a caller's printer bindings cannot change: the durable
   ledger's file names and record bytes must be the same whatever
   `*print-length*`, `*print-readably*` or `*print-dup*` the calling thread
   has bound, or an acknowledged write could later read as absent or
   corrupt."
  (:require
   [ai.miniforge.content-hash.interface :as content-hash]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} plain-printing
  "Printer settings for EDN that `clojure.edn` reads back as written."
  {#'*print-length* nil
   #'*print-level* nil
   #'*print-meta* false
   #'*print-namespace-maps* false
   #'*print-readably* true
   #'*print-dup* false})

(defn ^{:stratum 0} plain-content-hash
  "The content hash of `x` in the form this ledger has stored since #2540:
   `content-hash-flat-maps`. Ledger file names and the export's key order
   hash vectors of scalars and strings, which print alike in either form.
   content-hash pins every printer var itself, so `plain-printing` is not
   bound here."
  [x]
  (content-hash/content-hash-flat-maps x))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} plain-pr-str
  [x]
  (with-bindings plain-printing (pr-str x)))
