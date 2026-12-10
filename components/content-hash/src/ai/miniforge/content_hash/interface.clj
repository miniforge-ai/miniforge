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
(ns ai.miniforge.content-hash.interface
  "Public API for the content-hash component.

   Provides domain-free deterministic content hashing primitives:
   - canonical-edn: serialize a value to a deterministic EDN string
   - content-hash: SHA-256 hex digest of the canonical EDN of a value

   This component carries no workflow/SDLC schema and is safe for any
   miniforge-family repo (thesium-workflows, miniforge-fleet, etc.) that
   needs tamper-evident hashing of arbitrary EDN-shaped data."
  (:require
   [ai.miniforge.content-hash.core :as core]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private plain-printing
  "The printer settings canonical EDN is printed under, whatever the caller
   has bound. `clojure.main` binds `*print-namespace-maps*` true for `-m`,
   `-e` and scripts, and a bound length or level limit truncates output."
  {#'*print-length*         nil
   #'*print-level*          nil
   #'*print-meta*           false
   #'*print-dup*            false
   #'*print-readably*       true
   #'*print-namespace-maps* false})

;------------------------------------------------------------------------------ Layer 1

;; Canonical EDN
(defn ^{:stratum 1} canonical-edn
  "Return a deterministic EDN string for `x`.

   Maps are serialized with keys sorted under a stable, type-aware
   comparator; sets are sorted; sequential collections preserve order;
   instants render as `#inst` literals whether they arrive as a
   `java.time.Instant` or a `java.util.Date`; other scalars pass
   through. Logically equal inputs produce identical output regardless
   of original insertion order and of the caller's printer bindings.

   Throws `IllegalArgumentException` in two cases, rather than hashing
   a value under a rendering nothing has checked or quietly losing one:

   - an `inst?` value that is neither of those two types;
   - a map or set holding two entries that denote the same moment —
     say an `Instant` key and a `Date` key — since they are two entries
     going in and one coming out.

   Example:
     (canonical-edn {:b 2 :a 1}) ;; => \"{:a 1, :b 2}\"
     (canonical-edn {:a 1 :b 2}) ;; => \"{:a 1, :b 2}\""
  [x]
  (with-bindings plain-printing (core/canonical-edn x)))

;; SHA-256 content hash
(defn ^{:stratum 1} content-hash
  "Compute the SHA-256 hex digest of `x`'s canonical EDN.

   Returns a lowercase 64-character hex string. Equal data produces equal
   hashes, whatever the caller's printer bindings; distinct data produces
   distinct hashes (with cryptographic probability).

   Throws the same `IllegalArgumentException` cases `canonical-edn`
   does — an unsupported `inst?` type, or a map/set whose entries would
   collapse onto one instant — since it digests that same string.

   Example:
     (content-hash {:a 1 :b 2})
     ;; => \"c7e0...\" (64-char hex string)"
  [x]
  (with-bindings plain-printing (core/content-hash x)))

(comment
  (canonical-edn {:a/x 1 :a/y 2}))
