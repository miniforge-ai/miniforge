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
(ns ai.miniforge.sandbox-http.request
  "API surface class 2. Capture the signed local N5 request before decoding.
   The listener must bound the request before buffering and retain duplicates."
  (:import
   (java.security MessageDigest)
   (java.util Locale)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} fields
  #{"x-miniforge-caller" "x-miniforge-principal" "x-miniforge-timestamp"
    "x-miniforge-signature" "idempotency-key" "content-type" "sandbox-event-version"})

(defn- ^{:stratum 0} digest [^bytes body]
  (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") body))))

(defn- ^{:stratum 0} valid? [pattern text]
  (and (string? text) (re-matches pattern text)))

(defn- ^{:stratum 0} principal [text]
  (when (string? text)
    (when-let [id (parse-uuid text)]
      (when (= text (str id)) id))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} accept [found pair]
  (if (and (vector? pair) (= 2 (count pair))
           (valid? #"\A[!#$%&'*+.^_`|~A-Za-z0-9-]+\z" (first pair))
           (valid? #"\A[\x20-\x7e\t]*\z" (second pair)))
    (let [[k v] pair
          name (.toLowerCase ^String k Locale/ROOT)]
      (cond
        (#{"content-encoding" "authorization" "cookie"} name) (reduced nil)
        (not (fields name)) found
        (or (contains? found name) (re-find #"," v)) (reduced nil)
        :else (assoc found name v)))
    (reduced nil)))

(defn- ^{:stratum 1} material [method target headers bytes]
  (let [caller (headers "x-miniforge-caller")
        id (principal (headers "x-miniforge-principal"))
        time (headers "x-miniforge-timestamp")
        signature (headers "x-miniforge-signature")
        key (headers "idempotency-key")
        media (headers "content-type")]
    (when (and (valid? #"\A[A-Za-z0-9_-]{1,256}\z" caller) id
               (valid? #"\A[0-9]{1,12}\z" time) (valid? #"\A[0-9a-f]{64}\z" signature)
               (or (nil? key) (valid? #"\A[A-Za-z0-9_-]{1,128}\z" key)))
      {:material/caller-id caller :material/principal-id id
       :material/timestamp time :material/signature signature
       :material/request (cond-> {:request/method method :request/target target :request/body-sha256 (digest bytes)}
                           key (assoc :request/idempotency-key key)
                           media (assoc :request/content-type media))})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} capture
  "Supply a bounded origin-form request with raw header pairs and body bytes.
   Only the private copy can be used for decoding after authentication."
  [limit input]
  (when (and (pos-int? limit) (map? input) (not (record? input)) (not (sorted? input)) (= 4 (count input)))
    (let [{:keys [method target headers body]} input]
      (when (and (#{"GET" "POST"} method) (valid? #"\A/v1/[!-~]+\z" target)
                 (vector? headers) (bytes? body) (<= (alength ^bytes body) limit))
        (when-let [values (reduce accept {} headers)]
          (let [copy (aclone ^bytes body)]
            (when-let [proof (material method target values copy)]
              {:proof proof :body copy :version (values "sandbox-event-version")})))))))
