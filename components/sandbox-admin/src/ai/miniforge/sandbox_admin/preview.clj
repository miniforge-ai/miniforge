;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2027 Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.sandbox-admin.preview
  "Limit preview links to separately granted origins."
  (:require
   [ai.miniforge.sandbox-admin.text :as text]
   [clojure.string :as str])
  (:import [java.net URI]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} browser-origin
  "An origin as a browser writes it, because the handler compares it with the
   Host and Origin headers as text: a lower-case host name, an IPv4 address or
   the IPv6 loopback, and no port when it is the scheme's default. Any other
   IPv6 address needs a host name: it has many spellings, and browsers send one."
  (let [octet "(?:25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])"
        ipv4  (str octet "(?:\\." octet "){3}")
        names "(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)*[a-z](?:[a-z0-9-]*[a-z0-9])?"
        port  "(?:6553[0-5]|655[0-2][0-9]|65[0-4][0-9]{2}|6[0-4][0-9]{3}|[1-5][0-9]{4}|[1-9][0-9]{0,3})"]
    (re-pattern (str "\\A(?!http://.*:80\\z|https://.*:443\\z)https?://(?:" ipv4 "|\\[::1\\]|" names ")(?::" port ")?\\z"))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} granted [{:keys [origin preview-grants]} id {:keys [previewId url] :as item}]
  (let [approved (get preview-grants [id previewId])]
    (if (and (string? approved) (<= (count approved) 270)
             (= url (str approved "/"))
             (str/starts-with? approved "https://")
             (re-matches browser-origin approved)
             (not= (.getHost (URI/create origin)) (.getHost (URI/create approved))))
      item
      (dissoc item :url))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} visible
  "Keep withdrawal and expiry information even when no link is safe to open."
  [{:keys [now] :as session} id {:keys [environmentId access observedAt expiresAt] :as env}]
  (let [available? (and (= id environmentId) (= "active" access)
                        (not (text/stale? now observedAt)) (not (text/past? now expiresAt)))
        display (if available? (partial granted session id) #(dissoc % :url))]
    (update env :previews #(mapv display %))))

(comment (granted {:origin "https://admin.test"} "env-1" {:previewId "pv-1"}))
