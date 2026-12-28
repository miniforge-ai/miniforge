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
(ns ai.miniforge.job-service-http.request
  "Bounded Ring body reads and the received request view used to authenticate signing material."
  (:require
   [ai.miniforge.job-service-http.response :as response]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import [java.io IOException InputStream]
           [java.nio ByteBuffer]
           [java.nio.charset CharacterCodingException StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} payload-too-large 413)

(defn ^{:stratum 0} method-name [method] (str/upper-case (name method)))

(defn ^{:stratum 0} utf8 [^bytes body]
  (try+
    (str (.decode (.newDecoder StandardCharsets/UTF_8) (ByteBuffer/wrap body)))
    (catch CharacterCodingException _ nil)))

(defn ^{:stratum 0} read-body [^InputStream body limit]
  (try+
    (if body (.readNBytes body (int (inc limit))) (byte-array 0))
    (catch IOException _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} view
  [{:keys [request-method uri query-string headers]} bytes]
  {:http/method (method-name request-method)
   :http/target (str uri (when (some? query-string) (str "?" query-string)))
   :http/headers headers
   :http/body bytes})

(defn ^{:stratum 1} too-large []
  (response/error :invalid-request :error/body-too-large payload-too-large))

(comment
  (view {:request-method :get :uri "/v1"} (byte-array 0)))
