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
(ns ai.miniforge.model-gateway.request
  "Checks a capsule's request against the gateway declaration and builds
   the headers of the upstream request (N11-delta-2 §5.8.5).

   A request is an http-kit request map. Its header names are lower case,
   and duplicate headers arrive joined by commas. The declaration is the
   backend's `:gateway` map from `backends.edn`."
  (:require
   [clojure.string :as str])
  (:import
   (java.nio.charset StandardCharsets)
   (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} removed-headers
  "Request headers never forwarded: hop-by-hop (RFC 9110 §7.6.1), those
   the upstream client sets itself, and those §5.4 removes."
  #{"connection" "keep-alive" "proxy-authenticate" "proxy-authorization"
    "proxy-connection" "te" "trailer" "transfer-encoding" "upgrade"
    "host" "content-length" "expect" "accept-encoding" "range" "if-range"
    "cookie"})

(defn- ^{:stratum 0} same-bytes?
  "True when strings `a` and `b` are equal, compared in constant time."
  [^String a b]
  (and (string? b)
       (MessageDigest/isEqual (.getBytes a StandardCharsets/UTF_8)
                              (.getBytes ^String b StandardCharsets/UTF_8))))

(defn- ^{:stratum 0} connection-options
  "Header names listed in a `Connection` header value, lower case."
  [value]
  (->> (str/split (or value "") #",")
       (map (comp str/lower-case str/trim))
       (remove str/blank?)))

(defn ^{:stratum 0} route-for
  "The `routes` entry whose method and path equal `method` and `path`."
  [routes method path]
  (first (filter #(and (= method (:method %)) (= path (:path %))) routes)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} credential-ok?
  "True when `token` is set, the client header holds exactly the scheme,
   one space and `token`, and every other auth header is absent or blank."
  [{:keys [client-header auth-headers]} token headers]
  (let [{header :name scheme :scheme} client-header]
    (and (not (str/blank? token))
         (same-bytes? (str scheme " " token) (get headers header))
         (every? #(str/blank? (get headers %)) (remove #{header} auth-headers)))))

(defn ^{:stratum 1} route-label
  "The evidence name of `request`'s route (§5.8.10): the matched declared
   route's method and path, `unmatched-route` for a declared method on an
   undeclared path, else `unmatched-method`. Never the client's own method
   or path, which a capsule could fill with the token."
  [routes {:keys [request-method uri]}]
  (let [method (str/upper-case (name request-method))]
    (if-let [{m :method p :path} (route-for routes method uri)]
      (str m " " p)
      (if (some #(= method (:method %)) routes) "unmatched-route" "unmatched-method"))))

(defn ^{:stratum 1} upstream-headers
  "The request's headers less `removed-headers`, the names its `Connection`
   header lists, and every auth header, plus the credential header."
  [{:keys [auth-headers credential-header]} value headers]
  (let [drop? (-> removed-headers
                  (into auth-headers)
                  (into (connection-options (get headers "connection"))))]
    (-> (into {} (remove (comp drop? key)) headers)
        (assoc credential-header value))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check
  "`{:route r}` when the gateway accepts `request`, else
   `{:refusal reason}`. A route that declares `:local` is accepted with no
   credential: the gateway answers it itself and sends nothing upstream.
   Every other request is checked in §5.8.5's order: credential, route,
   upgrade."
  [declaration token {:keys [request-method uri headers]}]
  (let [method (str/upper-case (name request-method))
        route  (route-for (:routes declaration) method uri)]
    (cond
      (:local route)                                   {:route route}
      (not (credential-ok? declaration token headers)) {:refusal :credential-not-issued}
      (nil? route)                                     {:refusal :path-not-allowed}
      (contains? headers "upgrade")                    {:refusal :upgrade-refused}
      :else                                            {:route route})))
