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
(ns ai.miniforge.model-gateway.response
  "Decides how the gateway relays an upstream response, and filters and
   redacts its headers (N11-delta-2 §5.8.7).

   Headers are a map of name to a vector of values, as `java.net.http`
   reports them. A `text/event-stream` response with no content coding is
   streamed. Every other response is read to its end before any of it is
   sent, because the server cannot abort a body once its headers are out."
  (:require
   [ai.miniforge.model-gateway.redact :as redact]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} removed-headers
  "Response headers never relayed: hop-by-hop, including the proxy
   authentication fields, which apply only to the next client on the
   chain (RFC 9110 §11.7.1, §11.7.3); framing and coding the gateway sets
   itself; cookies; and the digest fields of §5.4."
  #{"connection" "keep-alive" "proxy-connection" "te" "trailer"
    "transfer-encoding" "upgrade" "proxy-authenticate" "proxy-authentication-info"
    "content-length" "content-encoding"
    "set-cookie" "content-digest" "repr-digest" "digest" "content-md5"})

(def ^{:stratum 0} field-name
  "A field name as RFC 9110 §5.1 defines it: one or more tchars."
  #"[!#$%&'*+\-.^_`|~0-9A-Za-z]+")

(defn ^{:stratum 0} header
  "Every value of the header named `header-name` (lower case) in
   `headers`, comma-joined as one field value (RFC 9110 §5.3), or nil when
   it is absent. A repeated field is read whole, so a second
   `Content-Encoding` or `Connection` value is never overlooked."
  [headers header-name]
  (some->> (seq (mapcat (fn [[k vs]] (when (= header-name (str/lower-case k)) vs)) headers))
           (str/join ", ")))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} decoding
  "The content coding of a response: `:identity`, `:gzip`, `:deflate`, or
   `:unsupported` for any other coding or a list of codings, whether one
   field lists them or the field repeats."
  [headers]
  (case (some-> (header headers "content-encoding") str/trim str/lower-case)
    (nil "" "identity") :identity
    ("gzip" "x-gzip")   :gzip
    "deflate"           :deflate
    :unsupported))

(defn ^{:stratum 1} event-stream?
  "True when the response's media type, before any parameters, is
   `text/event-stream` and its Content-Type holds no comma. A repeated
   Content-Type, which `header` joins with commas, or a list in one field
   names more than one media type, so such a response is buffered; a comma
   in a quoted parameter is buffered too."
  [headers]
  (let [v (header headers "content-type")]
    (and (some? v) (not (str/includes? v ","))
         (= "text/event-stream" (-> v (str/split #";" 2) first str/trim str/lower-case)))))

(defn ^{:stratum 1} relayed-headers
  "`headers` less `removed-headers` and the names the `Connection` header
   lists. Each remaining name is redacted without regard to case, since
   HTTP/2 lowercases names, and then lower-cased; each value is redacted
   exactly. A header whose redacted name is not a `field-name` is dropped:
   a padded base64 form of the token ends in `=`, and the server library
   answers a response with such a name with its own `500`, whose body
   repeats the name."
  [redactor headers]
  (let [listed (set (map (comp str/lower-case str/trim)
                         (str/split (or (header headers "connection") "") #",")))
        drop?  (into removed-headers listed)]
    (into {}
          (comp (remove (fn [[k _]] (drop? (str/lower-case k))))
                (map (fn [[k vs]] [(str/lower-case (redact/redact-name redactor k))
                                   (mapv #(redact/redact redactor %) vs)]))
                (filter (fn [[k _]] (re-matches field-name k))))
          headers)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} plan
  "How to relay a response with `status` and `headers`: `{:refusal reason}`,
   or `{:mode :stream}` or `{:mode :buffer :decoding d}`."
  [status headers]
  (let [coding (decoding headers)]
    (cond
      (= 206 status)                                     {:refusal :response-partial}
      (= 101 status)                                     {:refusal :upgrade-refused}
      (= :unsupported coding)                            {:refusal :response-undecodable}
      (and (= :identity coding) (event-stream? headers)) {:mode :stream}
      :else                                              {:mode :buffer :decoding coding})))
