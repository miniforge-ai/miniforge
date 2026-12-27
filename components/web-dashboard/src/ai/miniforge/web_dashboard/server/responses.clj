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
(ns ai.miniforge.web-dashboard.server.responses
  "HTTP response helpers and static file serving."
  (:require
   [clojure.java.io :as io]
   [cheshire.core :as json]
   [ai.miniforge.coerce.interface :as coerce]
   [ai.miniforge.web-dashboard.messages :as messages]
   [hiccup2.core :refer [html]]))

;------------------------------------------------------------------------------ Layer 0

;; Content types
(def ^{:stratum 0} content-types
  "MIME types for static files."
  {".html" "text/html"
   ".css"  "text/css"
   ".js"   "application/javascript"
   ".json" "application/json"
   ".png"  "image/png"
   ".jpg"  "image/jpeg"
   ".jpeg" "image/jpeg"
   ".svg"  "image/svg+xml"
   ".gif"  "image/gif"
   ".ico"  "image/x-icon"})

(defn ^{:stratum 0} html-response
  "Render hiccup to HTML and return as HTTP response."
  [hiccup-data]
  {:status 200
   :headers {"Content-Type" "text/html; charset=utf-8"}
   :body (if (string? hiccup-data)
           hiccup-data
           (str (html hiccup-data)))})

(defn ^{:stratum 0} json-response
  "Return JSON response.

   Instants are stringified first: cheshire has no encoder for
   `java.time.Instant`, and every anomaly carries one under
   `:anomaly/at`, so a failure result would otherwise throw during
   encoding instead of reaching the client."
  [data]
  {:status 200
   :headers {"Content-Type" "application/json"}
   :body (json/generate-string (coerce/stringify-instants data))})

(defn ^{:stratum 0} not-found-response
  "Return 404 response, its text from the message catalog."
  []
  {:status 404
   :headers {"Content-Type" "text/plain; charset=utf-8"}
   :body (messages/t :http/not-found)})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} get-content-type
  "Get content type from file extension."
  [path]
  (or (some (fn [[ext type]]
              (when (.endsWith path ext) type))
            content-types)
      "application/octet-stream"))

;------------------------------------------------------------------------------ Layer 2

;; Response constructors
(defn ^{:stratum 2} serve-static-file
  "Serve a static file from resources/public."
  [path]
  (if-let [resource (io/resource (str "public" path))]
    {:status 200
     :headers {"Content-Type" (get-content-type path)}
     :body (io/input-stream resource)}
    (not-found-response)))
