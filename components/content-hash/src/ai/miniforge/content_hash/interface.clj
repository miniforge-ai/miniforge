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
   [ai.miniforge.content-hash.digest :as digest]))

;------------------------------------------------------------------------------ Layer 0

;; Canonical EDN
(defn ^{:stratum 0} canonical-edn
  "Return a deterministic EDN string for `x`.

   Maps are serialized with keys sorted under a stable, type-aware
   comparator; sets are sorted; sequential collections preserve order;
   instants render as `#inst` literals whether they arrive as a
   `java.time.Instant` or a `java.util.Date`; other scalars pass
   through. Logically equal inputs produce identical output regardless
   of original insertion order, and regardless of the caller's printer
   bindings. A map whose keys all share one namespace always prints in
   namespace-map form, `#:a{:b 1}`, never `{:a/b 1}`.

   Throws `IllegalArgumentException` in two cases, rather than hashing
   a value under a rendering nothing has checked or quietly losing one:

   - an `inst?` value that is neither of those two types;
   - a map or set holding two entries that denote the same moment —
     say an `Instant` key and a `Date` key — since they are two entries
     going in and one coming out.

   Example:
     (canonical-edn {:b 2 :a 1}) ;; => \"{:a 1, :b 2}\"
     (canonical-edn {:a 1 :b 2}) ;; => \"{:a 1, :b 2}\"
     (canonical-edn {:a/x 1})    ;; => \"#:a{:x 1}\""
  [x]
  (digest/canonical-edn x))

;; SHA-256 content hash
(defn ^{:stratum 0} content-hash
  "Compute the SHA-256 hex digest of `x`'s canonical EDN.

   Returns a lowercase 64-character hex string. Equal data produces equal
   hashes; distinct data produces distinct hashes (with cryptographic
   probability).

   Throws the same `IllegalArgumentException` cases `canonical-edn`
   does — an unsupported `inst?` type, or a map/set whose entries would
   collapse onto one instant — since it digests that same string.

   Example:
     (content-hash {:a 1 :b 2})
     ;; => \"c7e0...\" (64-char hex string)"
  [x]
  (digest/content-hash x))

(defn ^{:stratum 0} content-hash-flat-maps
  "The SHA-256 hex digest of `x`'s canonical EDN with
   `*print-namespace-maps*` pinned to false: a map whose keys all share
   one namespace prints `{:a/b 1}`, not `#:a{:b 1}`, and a map key that
   is itself a map sorts by that text. Otherwise the same walk and
   refusals as `content-hash`, pinned the same way, so it gives one
   digest whatever thread runs it.

   It exists for digests already stored in that form. agent-environment's
   ledger keeps a request digest in every reservation (since #2540) and
   compares a replayed request against it; those digests were computed
   with the var bound false. New callers use `content-hash`."
  [x]
  (digest/content-hash-flat-maps x))
