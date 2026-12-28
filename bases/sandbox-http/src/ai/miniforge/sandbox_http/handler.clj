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
(ns ai.miniforge.sandbox-http.handler
  "API surface class 2. Handle one signed local request."
  (:require
   [ai.miniforge.sandbox-http.local :as local]
   [ai.miniforge.sandbox-http.response :as response]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io InputStream)
   (java.nio.file Path)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} recoverable? [value]
  ;; Slingshot selectors see thrown values, including maps.
  (not (instance? Error value)))

(defn- ^{:stratum 0} dispatch! [{:keys [owner path limit response-limit perform!]} raw]
  (let [body (when (response/plain? raw) (:body raw))
        bytes (when (instance? InputStream body)
                (.readNBytes ^InputStream body (int (inc limit))))
        overflow? (and bytes (> (alength ^bytes bytes) limit))
        request (when (and bytes (not overflow?))
                  (local/read-local owner path limit (assoc raw :body bytes)))]
    (cond
      (nil? bytes) (response/empty-reply 401)
      overflow? (response/empty-reply 413)
      (int? request) (response/empty-reply request)
      :else
      (let [target (get-in request [:read :path])
            command (cond-> request
                      (and response-limit target (re-matches #"/v1/(?:environments|operations)/[^/]+/events" target))
                      (assoc-in [:read :response-limit] response-limit))
            reply (response/render request (perform! command))]
        (if (and response-limit (> (alength ^bytes (:body reply)) response-limit))
          (response/empty-reply 503)
          reply)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} handle
  "Supply a bounded raw request with header pairs, exact target and body stream.
   The transport owns framing, timeouts and closing. The service must authorize
   each request, fence delivery and supply only bounded, safe projections.
   A 503 may follow an accepted mutation. Never dispatch an implicit retry."
  [settings raw]
  (try+
    (let [{:keys [owner path limit response-limit perform!]} (when (response/plain? settings) settings)]
      (if (and (response/plain? owner) (instance? Path path)
               (pos-int? limit) (< limit Integer/MAX_VALUE) (fn? perform!)
               (or (not (contains? settings :response-limit))
                   (and (pos-int? response-limit) (< response-limit Integer/MAX_VALUE))))
        (dispatch! settings raw)
        (response/empty-reply 503)))
    (catch InterruptedException _
      (let [answer (response/empty-reply 503)]
        (.interrupt (Thread/currentThread))
        answer))
    (catch recoverable? _ (response/empty-reply 503))))

(comment (handle {} nil))
