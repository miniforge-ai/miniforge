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
(ns ai.miniforge.job-service-http.signed
  "The material caller-identity's signed adapter checks, read from a request's headers
   and body. A header left out leaves its key out, and the adapter refuses the material;
   nothing here decides who the caller is."
  (:import
   [java.security MessageDigest]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} field-headers
  "The header each signed field travels in, lowercase as the server sees it."
  {:material/caller-id "x-miniforge-caller"
   :material/principal-id "x-miniforge-principal"
   :material/timestamp "x-miniforge-timestamp"
   :material/signature "x-miniforge-signature"})

(def ^{:stratum 0} request-headers
  "The request headers the signature covers, besides the method, target and body."
  {:request/idempotency-key "idempotency-key"
   :request/content-type "content-type"})

(defn ^{:stratum 0} sha256-hex
  "Lowercase hex SHA-256 of `body`."
  [^bytes body]
  (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest (MessageDigest/getInstance "SHA-256") body))))

(defn ^{:stratum 0} principal-id
  "The UUID the principal header `text` spells, when `text` is its lowercase hyphenated
   form, the form the signature covers; else `text`, which the adapter refuses. So the
   header text is always the text signed."
  [text]
  (let [id (parse-uuid text)]
    (if (and id (= text (str id))) id text)))

(defn- ^{:stratum 0} sent
  "The values of `named` found in the request's `found` headers, by key."
  [named found]
  (into {} (keep (fn [[k header]] (when-some [v (get found header)] [k v]))) named))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} material
  "The signed adapter's material for the request `view`: the fields its headers carry,
   and the request as received."
  [{:http/keys [method target headers body]}]
  (let [fields (sent field-headers headers)]
    (cond-> (assoc fields :material/request
                   (merge {:request/method method :request/target target :request/body-sha256 (sha256-hex body)}
                          (sent request-headers headers)))
      (contains? fields :material/principal-id) (update :material/principal-id principal-id))))

(comment
  (material {:http/method "GET" :http/target "/v1" :http/headers {"x-miniforge-caller" "app-a"}
             :http/body (byte-array 0)}))
