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
(ns ai.miniforge.llm.protocols.impl.llm-client.backend-schema
  "The schema `llm/backends.edn` is validated against when it loads
   (`settings`): a map of backend keywords to backend maps. A backend's
   other fields stay open; its `:gateway` map (N11-delta-2 §5.8.1) is
   closed, so a misspelled or unknown field fails the load."
  (:require
   [clojure.string :as str]
   [malli.core :as m]
   [malli.error :as me]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.net URI URISyntaxException)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} EnvName
  "An environment variable name: upper-case letters, digits and `_`, not
   starting with a digit."
  [:re #"\A[A-Z_][A-Z0-9_]*\z"])

(def ^{:stratum 0} HeaderName
  "A header name in lower case, as the gateway's server reports it: an
   HTTP token (RFC 9110 §5.6.2) with no upper-case letter."
  [:re #"\A[a-z0-9!#$%&'*+.^_`|~-]+\z"])

(def ^{:stratum 0} AuthScheme
  "The auth scheme the client header's value starts with, such as
   `Bearer`: an HTTP token (RFC 9110 §11.1), in any case."
  [:re #"\A[A-Za-z0-9!#$%&'*+.^_`|~-]+\z"])

(def ^{:stratum 0} EventName
  "A server-sent event name. The gateway writes it as one line of the
   event that ends a cut stream (§5.8.7 item 4), so it holds no CR or LF."
  [:re #"\A[^\r\n]+\z"])

(def ^{:stratum 0} Route
  "One request the gateway accepts. A `:local` route is answered by the
   gateway itself with a 204, and every HEAD route is local, since the
   server adds `Content-Length` to any other response to HEAD
   (§5.8.7 item 7). A path is `/`-led segments of the URI path
   characters of RFC 3986 §3.3, each `%` starting a two-digit hex escape,
   as a request carries it. It holds no space, control or non-ASCII
   character, and no `?` or `#`, since a request's path holds no query or
   fragment (§5.8.5)."
  [:and
   [:map {:closed true}
    [:method [:enum "GET" "POST" "PUT" "PATCH" "DELETE" "HEAD"]]
    [:path [:re #"\A(?:/(?:[A-Za-z0-9._~!$&'()*+,;=:@-]|%[0-9A-Fa-f]{2})*)+\z"]]
    [:local {:optional true} [:map {:closed true} [:status [:= 204]]]]]
   [:fn (fn [{:keys [method local]}] (or (not= "HEAD" method) (some? local)))]])

(defn- ^{:stratum 0} https-origin?
  "True when `s` is a URL whose scheme is `https` in lower case, with a
   host, an optional port and no user info, path, query or fragment: the
   relay appends each request's path and query to it (§5.8.5). False for
   a string that does not parse."
  [s]
  (try+
    (let [max-tcp-port 65535
          uri          (URI. s)
          port         (.getPort uri)]
      (and (= "https" (.getScheme uri))
           (not (str/blank? (.getHost uri)))
           (or (= -1 port) (<= 1 port max-tcp-port))
           (nil? (.getRawUserInfo uri))
           (str/blank? (.getRawPath uri))
           (nil? (.getRawQuery uri))
           (nil? (.getRawFragment uri))))
    (catch URISyntaxException _ false)))

(defn- ^{:stratum 0} auth-headers-cover-both?
  "True when `:auth-headers` holds the client and credential headers. The
   gateway removes only the listed headers before it forwards a request
   (§5.8.5), so an unlisted client header would carry the token upstream."
  [{:keys [client-header credential-header auth-headers]}]
  (every? (set auth-headers) [(:name client-header) credential-header]))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Gateway
  "A backend's `:gateway` declaration (§5.8.1). Its `:auth-headers` hold
   its client and credential headers."
  [:and
   [:map {:closed true}
    [:credential-env EnvName]
    [:token-env EnvName]
    [:base-url-env EnvName]
    [:upstream [:and :string [:fn https-origin?]]]
    [:client-header [:map {:closed true}
                     [:name HeaderName]
                     [:scheme AuthScheme]]]
    [:credential-header HeaderName]
    [:auth-headers [:vector {:min 1} HeaderName]]
    [:routes [:vector {:min 1} Route]]
    [:stream-interrupted [:map {:closed true}
                          [:event EventName]
                          [:data [:map [:error {:optional true} [:maybe map?]]]]]]
    [:provider-env [:vector EnvName]]
    [:drain-ms {:optional true} pos-int?]
    [:build-timeout-ms {:optional true} pos-int?]
    [:secret-wait-ms {:optional true} pos-int?]]
   [:fn {:error/path [:auth-headers]} auth-headers-cover-both?]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invalid-path
  "The path of the first value in `data`, the whole file, that the schema
   refuses, as a vector from the file's root
   (`[:claude :gateway :upstream]`), or nil when `data` is valid. The file
   is a map of backend keywords to backend maps, each with an optional
   `Gateway`. An unknown key's path ends with the key."
  [data]
  (some-> (m/explain [:map-of :keyword [:map [:gateway {:optional true} Gateway]]] data)
          :errors first me/error-path))
