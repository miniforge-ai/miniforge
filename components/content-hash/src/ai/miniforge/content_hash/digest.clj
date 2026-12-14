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
(ns ai.miniforge.content-hash.digest
  "Canonical EDN text and its SHA-256 digest.

   `core` builds the canonical form; this namespace prints it and hashes
   the text. They are two namespaces so that neither uses more than three
   layers (SL003)."
  (:require
   [ai.miniforge.content-hash.core :as core]))

;------------------------------------------------------------------------------ Layer 0

;; SHA-256 digest
(defn- ^{:stratum 0} sha256-hex
  "Compute the SHA-256 digest of the given UTF-8 string and return it as a
   lowercase hex string (64 characters)."
  [s]
  (let [digest (java.security.MessageDigest/getInstance "SHA-256")
        bytes  (.digest digest (.getBytes ^String s "UTF-8"))]
    (apply str (map #(format "%02x" %) bytes))))

;; Canonical EDN
(defn- ^{:stratum 0} canonical-text
  "`x`'s canonical form printed by `core/pinned-pr-str`, with
   `*print-namespace-maps*` pinned to `namespace-maps?` for both the key
   order and the final text."
  [namespace-maps? x]
  (core/pinned-pr-str namespace-maps? (core/->canonical namespace-maps? x)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} canonical-edn
  "Return a deterministic EDN string for `x`.

   Maps are emitted with keys sorted under a stable comparator; sets are
   sorted; sequential collections preserve order; instants render as
   `#inst` literals. The output is suitable as input to a content hash
   because logically equal values produce identical strings regardless
   of original insertion order.

   The caller's `*print-length*`, `*print-level*`, `*print-meta*`,
   `*print-dup*`, `*print-readably*` and `*print-namespace-maps*` do not
   reach the output. A map whose keys all share one namespace prints
   `#:a{:b 1}`. See `core/pinned-pr-str`.

   Throws `IllegalArgumentException` on an unsupported `inst?` type, and
   on a map or set whose entries would collapse onto one instant — see
   `inst->literal` and `refuse-collapse!` in `core`."
  [x]
  (canonical-text true x))

(defn ^{:stratum 1} content-hash-flat-maps
  "The SHA-256 digest of `x`'s canonical EDN printed with
   `*print-namespace-maps*` pinned to false, so a map whose keys all
   share one namespace prints `{:a/b 1}`. See `core/pinned-pr-str`."
  [x]
  (sha256-hex (canonical-text false x)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} content-hash
  "Compute the SHA-256 digest of the canonical EDN of `x`.

   Returns a lowercase 64-character hex string. Logically equal values
   (e.g. maps with identical keys/values regardless of insertion order)
   produce identical hashes.

   Throws whatever `canonical-edn` throws — it is the same walk."
  [x]
  (sha256-hex (canonical-edn x)))
