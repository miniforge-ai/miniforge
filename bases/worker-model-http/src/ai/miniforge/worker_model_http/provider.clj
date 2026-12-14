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
(ns ai.miniforge.worker-model-http.provider
  "The trusted OpenAI Responses executor. The sandbox supplies no endpoint or headers."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.worker-model-http.json :as json]
   [ai.miniforge.worker-model-http.request :as request]
   [ai.miniforge.worker-model-http.response :as response]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.net HttpURLConnection Proxy URI]
   [java.nio.charset StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private endpoint (URI/create "https://api.openai.com/v1/responses"))

(def ^{:stratum 0} ^:private connect-timeout-ms 5000)

(def ^{:stratum 0} ^:private read-timeout-ms 120000)

(def ^{:stratum 0} ^:private max-result-bytes (* 4 1024 1024))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} send! [api-key ^String input]
  (let [payload (.getBytes input StandardCharsets/UTF_8)
        ^HttpURLConnection conn (.openConnection (.toURL endpoint) Proxy/NO_PROXY)]
    (doto conn
      (.setInstanceFollowRedirects false)
      (.setConnectTimeout connect-timeout-ms)
      (.setReadTimeout read-timeout-ms)
      (.setRequestMethod "POST")
      (.setRequestProperty "Content-Type" "application/json")
      (.setRequestProperty "Authorization" (str "Bearer " api-key))
      (.setFixedLengthStreamingMode (alength payload))
      (.setDoOutput true))
    (try+
      (with-open [out (.getOutputStream conn)]
        (.write out payload))
      (let [status (.getResponseCode conn)
            request-id (.getHeaderField conn "x-request-id")
            body (when (= 200 status)
                   (with-open [in (.getInputStream conn)]
                     (let [payload (json/read-utf8 in max-result-bytes)]
                       (when (string? payload) (json/decode payload)))))]
        (or (response/provider-result body)
            (when request-id {:model/provider-id request-id})))
      (finally (.disconnect conn)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} generate! [api-key {:model/keys [destination id input]}]
  (let [body (json/decode input)]
    (when (and (= :openai/responses destination) (map? body)
               (= input (request/provider-input {:model/id id} (assoc body "stream" true))))
      (send! api-key input))))

(comment ::trusted-openai-provider)
