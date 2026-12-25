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
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} EnvName
  "An environment variable name: upper-case letters, digits and `_`, not
   starting with a digit."
  [:re #"\A[A-Z_][A-Z0-9_]*\z"])

(def ^{:stratum 0} HeaderName
  "A header name in lower case, as the gateway's server reports it."
  [:re #"\A[a-z0-9-]+\z"])

(def ^{:stratum 0} Route
  "One request the gateway accepts. A `:local` route is answered by the
   gateway itself with a 204, and every HEAD route is local, since the
   server adds `Content-Length` to any other response to HEAD
   (§5.8.7 item 7)."
  [:and
   [:map {:closed true}
    [:method [:enum "GET" "POST" "PUT" "PATCH" "DELETE" "HEAD"]]
    [:path [:re #"\A/\S*\z"]]
    [:local {:optional true} [:map {:closed true} [:status [:= 204]]]]]
   [:fn {:error/message "a HEAD route must be :local"}
    (fn [{:keys [method local]}] (or (not= "HEAD" method) (some? local)))]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Gateway
  "A backend's `:gateway` declaration (§5.8.1)."
  [:map {:closed true}
   [:credential-env EnvName]
   [:token-env EnvName]
   [:base-url-env EnvName]
   [:upstream [:re #"\Ahttps://[^/\s]+\z"]]
   [:client-header [:map {:closed true}
                    [:name HeaderName]
                    [:scheme [:and :string [:fn (complement str/blank?)]]]]]
   [:credential-header HeaderName]
   [:auth-headers [:vector {:min 1} HeaderName]]
   [:routes [:vector {:min 1} Route]]
   [:stream-interrupted [:map {:closed true} [:event [:string {:min 1}]] [:data map?]]]
   [:provider-env [:vector EnvName]]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invalid-path
  "The path of the first value in `data`, the whole file, that the schema
   refuses, as a vector from the file's root
   (`[:claude :gateway :upstream]`), or nil when `data` is valid. The file
   is a map of backend keywords to backend maps, each with an optional
   `Gateway`. An unknown key's path ends with the key."
  [data]
  (some-> (m/explain [:map-of :keyword [:map [:gateway {:optional true} Gateway]]] data)
          :errors first :in vec))
