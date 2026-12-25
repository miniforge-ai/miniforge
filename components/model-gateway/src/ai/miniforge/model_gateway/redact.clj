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
(ns ai.miniforge.model-gateway.redact
  "The forms of a credential value that a response can echo, and a
   redactor that replaces each with the same form of the token
   (N11-delta-2 §5.8.8). The relay redacts whole bodies and whole
   server-sent events, so no form is split across the text it redacts.

   Bytes travel as ISO-8859-1 strings. That charset maps each byte to one
   char and back, so `java.util.regex` matches bytes at native speed under
   babashka. The gateway runs in its sidecar under babashka with no other
   miniforge code, so this namespace requires only Clojure and the JDK."
  (:require
   [clojure.string :as str])
  (:import
   (java.nio.charset StandardCharsets)
   (java.util Base64 Base64$Encoder)
   (java.util.regex Pattern)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} min-value-bytes
  "The shortest credential value the gateway serves, in bytes. A blank value
   has no forms, and a pattern of none matches at every position. A short
   one matches ordinary text, so redaction would rewrite responses; below
   6 bytes the aligned base64 forms do not all exist, so §5.8.8's matching
   is incomplete. Provider keys are far longer; 16 bytes refuses a blank,
   placeholder or truncated value and no real key."
  16)

(defn ^{:stratum 0} bytes->latin1
  "Byte array `b` as a string of one char per byte."
  ^String [^bytes b]
  (String. b StandardCharsets/ISO_8859_1))

(defn ^{:stratum 0} latin1->bytes
  "The bytes of `s`, a string of one char per byte."
  ^bytes [^String s]
  (.getBytes s StandardCharsets/ISO_8859_1))

(defn- ^{:stratum 0} ascii-lower
  "`s` with A-Z lowered and every other char kept, the folding
   `Pattern/CASE_INSENSITIVE` does without `UNICODE_CASE`."
  [^String s]
  (apply str (map #(if (<= (int \A) (int %) (int \Z)) (char (+ (int %) 32)) %) s)))

(defn- ^{:stratum 0} alternation
  "A pattern matching any of `forms`, longest first so the longest wins
   at each position, compiled with `flags`."
  [forms flags]
  (Pattern/compile (str/join "|" (map #(Pattern/quote %) (sort-by (comp - count) forms))) flags))

(defn- ^{:stratum 0} hex
  "`b` in hex, lower case."
  [^bytes b]
  (apply str (map #(format "%02x" (bit-and % 0xff)) b)))

(defn- ^{:stratum 0} base64-forms
  "`b`'s forms under `encoder`: whole with and without padding, then the
   part of the output that depends on `b` alone when `b` starts at byte
   offset 0, 1 or 2 of a longer input. That part is the run of 4-char
   groups whose 3 input bytes all come from `b`; it is nil when there is
   none."
  [^Base64$Encoder encoder ^bytes b]
  (let [n        (alength b)
        unpadded (.withoutPadding encoder)
        aligned  (fn [k]
                   (let [input (byte-array (+ k n))
                         _     (System/arraycopy b 0 input k n)
                         out   (.encodeToString unpadded input)
                         start (* 4 (quot (+ k 2) 3))
                         end   (* 4 (quot (+ k n) 3))]
                     (when (< start end)
                       (subs out start end))))]
    (into [(.encodeToString encoder b) (.encodeToString unpadded b)]
          (map aligned [0 1 2]))))

(defn ^{:stratum 0} redact
  "`s` (latin-1) with every form of the value replaced, matched exactly:
   for bodies and header values."
  [{:keys [pattern replacements]} ^String s]
  (str/replace s pattern replacements))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} redact-name
  "Header name `s` with every form of the value replaced, matched without
   regard to ASCII case. HTTP/2 lowercases field names (RFC 9113 §8.2.1),
   so a name can carry a form lowercased (§5.8.8)."
  [{:keys [name-pattern name-replacements]} ^String s]
  (str/replace s name-pattern #(get name-replacements (ascii-lower %))))

(defn ^{:stratum 1} forms
  "Every form of `b` that §5.8.8 matches, in a fixed order, as latin-1
   strings: raw, hex lower and upper, then base64 standard and URL-safe.
   An entry is nil when `b` is too short to have that form."
  [^bytes b]
  (let [h (hex b)]
    (-> [(bytes->latin1 b) h (str/upper-case h)]
        (into (base64-forms (Base64/getEncoder) b))
        (into (base64-forms (Base64/getUrlEncoder) b)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} redactor
  "A redactor of credential `value` by `token`, both strings. Each form of
   the value is replaced by the token's form at the same position in
   `forms`. A value form that occurs twice keeps its first replacement.
   The name pattern matches the same forms without regard to ASCII case;
   forms that differ only in case (hex lower and upper) share one key, the
   first form's, with that form's token replacement. Returns
   `{:refusal :value-too-short}` for a value shorter than
   `min-value-bytes`, blank or nil included: the gateway does not start
   without a redactor."
  [value ^String token]
  (let [value-bytes (.getBytes (str value) StandardCharsets/UTF_8)]
    (if (< (alength value-bytes) min-value-bytes)
      {:refusal :value-too-short}
      (let [pairs        (->> (map vector
                                   (forms value-bytes)
                                   (forms (.getBytes token StandardCharsets/UTF_8)))
                              (filter (comp seq first)))
            first-wins   (fn [key-of]
                           (reduce (fn [m [v t]] (let [k (key-of v)] (if (contains? m k) m (assoc m k (or t "")))))
                                   {}
                                   pairs))
            replacements (first-wins identity)
            names        (first-wins ascii-lower)]
        {:replacements      replacements
         :pattern           (alternation (keys replacements) 0)
         :name-replacements names
         :name-pattern      (alternation (keys names) Pattern/CASE_INSENSITIVE)}))))
