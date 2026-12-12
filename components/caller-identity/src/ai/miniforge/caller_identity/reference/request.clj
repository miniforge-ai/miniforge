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
(ns ai.miniforge.caller-identity.reference.request
  "A signed request's canonical form and its HMAC-SHA256 signature. The form is one line
   per field: scheme tag, method, target (path and query as received), timestamp, caller
   id, principal id, Idempotency-Key, Content-Type and the body's SHA-256 hex. A header
   is `-` when absent and `=` then its value when present, so empty differs from none."
  (:require
   [ai.miniforge.caller-identity.refusal :as refusal]
   [clojure.string :as str]
   [malli.core :as m])
  (:import
   [java.nio.charset StandardCharsets]
   [java.security MessageDigest]
   [javax.crypto Mac]
   [javax.crypto.spec SecretKeySpec]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} scheme
  "The first line of every canonical form. It changes only when the form does, so a
   signature made for one form never verifies under another."
  "miniforge-request-v1")

(def ^{:stratum 0} algorithm "HmacSHA256")

(def ^{:stratum 0} SigningKey
  "A caller's request-signing key: 32 to 64 bytes as lowercase hex."
  [:re #"\A(?:[0-9a-f]{2}){32,64}\z"])

(def ^{:stratum 0} Line
  "Text without a line break, so a field cannot stand in for the fields after it."
  [:re #"\A[^\r\n]*\z"])

(defn ^{:stratum 0} effective-key
  "`signing-key` as HMAC-SHA256 uses it: zero-padded to its 64-byte block, so trailing
   zero bytes change nothing. Written without them, so equal keys compare equal."
  [signing-key]
  (str/replace signing-key #"(?:00)+\z" ""))

(defn- ^{:stratum 0} header-field
  [value]
  (if (some? value) (str "=" value) "-"))

(defn- ^{:stratum 0} utf8
  ^bytes [^String text]
  (.getBytes text StandardCharsets/UTF_8))

;; Hex by hand, not `java.util.HexFormat`, which babashka does not expose.
(defn- ^{:stratum 0} hex-bytes
  ^bytes [hex]
  (byte-array (map #(unchecked-byte (Integer/parseInt (apply str %) 16)) (partition 2 hex))))

(defn- ^{:stratum 0} hex-text
  [bytes]
  (apply str (map #(format "%02x" (bit-and % 0xff)) bytes)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Request
  "CLOSED. The request as the server received it. The server fills this in from the
   request itself; nothing here comes from what the caller says about its request."
  [:map {:closed true}
   [:request/method [:re #"\A[A-Z]{1,16}\z"]]
   [:request/target [:re #"\A/[^\r\n]*\z"]]
   [:request/idempotency-key {:optional true} Line]
   [:request/content-type {:optional true} Line]
   [:request/body-sha256 [:re #"\A[0-9a-f]{64}\z"]]])

(defn ^{:stratum 1} canonical
  "The text a caller signs for `material`. The principal id is written in its lowercase
   hyphenated UUID form, whatever form the caller sent; the timestamp and headers as sent."
  [{:material/keys [caller-id principal-id timestamp request]}]
  (let [{:request/keys [method target idempotency-key content-type body-sha256]} request]
    (str/join "\n" [scheme method target timestamp caller-id (str principal-id)
                    (header-field idempotency-key) (header-field content-type) body-sha256])))

(defn- ^{:stratum 1} hmac-hex
  [signing-key text]
  (let [mac (doto (Mac/getInstance algorithm)
              (.init (SecretKeySpec. (hex-bytes signing-key) algorithm)))]
    (hex-text (.doFinal mac (utf8 text)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} signature
  "Lowercase hex HMAC-SHA256 of `material`'s canonical form under `signing-key`; or
   invalid-input, naming no key, when `signing-key` is not a `SigningKey`."
  [signing-key material]
  (if (m/validate SigningKey signing-key)
    (hmac-hex signing-key (canonical material))
    (refusal/invalid SigningKey signing-key)))

(defn ^{:stratum 2} signed?
  "True when `material`'s `:material/signature` is its signature under `signing-key`,
   compared in constant time."
  [signing-key material]
  (MessageDigest/isEqual (utf8 (hmac-hex signing-key (canonical material)))
                         (utf8 (str (:material/signature material)))))

(comment
  (let [material {:material/caller-id "app-a" :material/principal-id (random-uuid) :material/timestamp "1765454400"
                  :material/request {:request/method "GET" :request/target "/v1/workflows"
                                     :request/body-sha256 (apply str (repeat 64 "0"))}}]
    [(canonical material) (signature (apply str (repeat 64 "a")) material)]))
