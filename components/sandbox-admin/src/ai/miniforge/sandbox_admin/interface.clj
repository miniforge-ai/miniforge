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
(ns ai.miniforge.sandbox-admin.interface
  "API surface class 2: the Sandbox admin portal as a Ring handler over the v1
   Sandbox API (N5 Sandbox delta). It holds no authority: every page asks the
   service, which decides what this caller may see and do."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-admin.handler :as handler]
   [ai.miniforge.sandbox-admin.text :refer [t]]
   [clojure.string :as str]
   [malli.core :as m])
  (:import
   [java.net URI URISyntaxException]
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} browser-origin?
  "True when `text` is spelled as a browser spells an origin, so that it can
   be compared with a Host or Origin header as it stands."
  [text]
  (let [uri (try (URI. text) (catch URISyntaxException _ nil))
        [scheme host port] (when uri [(.getScheme ^URI uri) (.getHost ^URI uri) (.getPort ^URI uri)])]
    (and (some? host)
         (contains? #{"http" "https"} scheme)
         (< port 65536)
         (not= port (get {"http" 80 "https" 443} scheme))
         (= text (str scheme "://" (str/lower-case host) (when (pos? port) (str ":" port)))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Options
  "`:origin` as a browser writes it: lower case, and no port when it is the
   scheme's default. Any other spelling would never match a request."
  [:map {:closed true}
   [:origin [:and :string [:fn browser-origin?]]]
   [:authenticate fn?]
   [:clock {:optional true} fn?]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} handler
  "The portal's Ring handler, or an invalid-input anomaly.
   `:origin` is the address browsers use; any other Host is refused.
   `(authenticate request)` returns nil, or this caller's session: a map whose
   `:request!` sends `{:method :path :headers}` to the v1 API with the caller's
   own credentials. It returns `{:status :body}`, the body as keyword-keyed
   data, or an anomaly when there was no reply. Credentials stay behind it."
  [options]
  (if (m/validate Options options)
    (handler/handler (merge {:clock #(Instant/now)} options))
    (anomaly/anomaly :invalid-input (t :problem/invalid) {})))
