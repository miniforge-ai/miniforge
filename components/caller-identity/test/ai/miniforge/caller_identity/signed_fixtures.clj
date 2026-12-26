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
(ns ai.miniforge.caller-identity.signed-fixtures
  "Signed requests as a caller makes them: the conformance scenario with a signing key
   per caller, a fixed clock, and material signed by the caller's key."
  (:require
   [ai.miniforge.caller-identity.conformance-scenario :as s]
   [ai.miniforge.caller-identity.interface :as ci])
  (:import
   [java.nio.charset StandardCharsets]
   [java.security MessageDigest]
   [java.time Instant]
   [java.util HexFormat]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} signing-keys
  "Marker keys a leak test can search for in any answer or refusal."
  {"app-a" (apply str (repeat 8 "5ec7e75e"))
   "app-b" (apply str (repeat 8 "b0b0cafe"))})

(def ^{:stratum 0} t0 (Instant/parse "2026-12-10T12:00:00Z"))

(defn ^{:stratum 0} sha256-hex
  [^String text]
  (.formatHex (HexFormat/of) (.digest (MessageDigest/getInstance "SHA-256") (.getBytes text StandardCharsets/UTF_8))))

(defn ^{:stratum 0} received
  "A submit of the body `{}` as the server received it, with `overrides` merged in."
  [& {:as overrides}]
  (merge {:request/method "POST" :request/target "/v1/jobs?trace=1" :request/idempotency-key "key-1"
          :request/content-type "application/json"
          :request/body-sha256 "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a"}
         overrides))

(defn ^{:stratum 0} unsigned
  "Material for `caller-id` acting for `principal-id`, sent at `t0` unless `:timestamp`
   says otherwise, describing `:request`, a submit unless given."
  [caller-id principal-id & {:keys [timestamp request]
                             :or {timestamp (str (.getEpochSecond ^Instant t0)) request (received)}}]
  {:material/caller-id caller-id :material/principal-id principal-id :material/timestamp timestamp
   :material/request request})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} directory (assoc s/scenario :directory/signing-keys signing-keys))

(defn ^{:stratum 1} at-offset
  "The Unix time `seconds` from `t0`, as a caller sends it."
  [seconds]
  (str (+ (.getEpochSecond ^Instant t0) seconds)))

(defn ^{:stratum 1} signed
  "`material` signed with `signing-key`, the caller's own unless given; app-a's for a
   caller with no key."
  ([material] (signed material (get signing-keys (:material/caller-id material) (get signing-keys "app-a"))))
  ([material signing-key] (assoc material :material/signature (ci/request-signature signing-key material))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} as
  "Signed material for `caller-id` acting for the scenario principal named `label`."
  [caller-id label & options]
  (signed (apply unsigned caller-id (s/id label) options)))
