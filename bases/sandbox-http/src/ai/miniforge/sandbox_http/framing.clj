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
(ns ai.miniforge.sandbox-http.framing
  "API surface class 2. One local HTTP exchange per private connection."
  (:require [clojure.string :as str])
  (:import
   (java.io ByteArrayInputStream InputStream)
   (java.util Locale)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} lines! [^InputStream input]
  (let [text (StringBuilder.)]
    (loop [remaining 8192]
      (when (pos? remaining)
        (let [b (.read input)
              n (.length text)]
          (cond
            (and (= b 10) (>= n 3) (= "\r\n\r" (.substring text (- n 3))))
            (str/split (.substring text 0 (- n 3)) #"\r\n" -1)

            (or (<= 32 b 126) (#{9 10 13} b))
            (do (.append text (char b)) (recur (dec remaining)))))))))

(defn- ^{:stratum 0} pair [line]
  (when-let [[_ k v] (re-matches #"([!#$%&'*+.^_`|~A-Za-z0-9-]+):([\t -~]*)" line)]
    [k (str/trim v)]))

(defn- ^{:stratum 0} length-of [method fields]
  (let [values (fields "content-length")]
    (cond
      (and (= method "GET") (or (nil? values) (= ["0"] values))) 0
      (and (= method "POST") (= 1 (count values)) (re-matches #"0|[1-9][0-9]{0,9}" (first values)))
      (parse-long (first values)))))

(defn- ^{:stratum 0} permitted? [fields]
  (and (= ["localhost"] (fields "host"))
       (or (nil? (fields "connection")) (= ["close"] (fields "connection")))
       (not-any? fields ["transfer-encoding" "te" "trailer" "upgrade" "expect" "origin" "proxy-connection"])))

(defn- ^{:stratum 0} collect [acc [k v]]
  (let [field (.toLowerCase ^String k Locale/ROOT)]
    (update acc field (fnil conj []) (if (#{"host" "connection"} field) (.toLowerCase ^String v Locale/ROOT) v))))

(defn ^{:stratum 0} send!
  "Write one bounded JSON response from the trusted local handler.
   Close without retry on invalid output or I/O failure."
  [limit output response]
  (let [{:keys [status headers body]} (when (and (map? response) (not (sorted? response))
                                                 (not (record? response)) (= 3 (count response))) response)
        size (when (bytes? body) (alength ^bytes body))]
    (when (and (pos-int? limit) size (<= 1 size limit)
               (instance? java.io.OutputStream output)
               (int? status) (#{200 202 400 401 403 404 406 409 410 413 415 422 503} status)
               (= {"Content-Type" "application/json" "Cache-Control" "no-store"} headers))
      (let [head (str "HTTP/1.1 " status " \r\nConnection: close\r\nContent-Type: application/json\r\n"
                      "Cache-Control: no-store\r\nContent-Length: " size "\r\n\r\n")]
        (.write ^java.io.OutputStream output (.getBytes head "US-ASCII"))
        (.write ^java.io.OutputStream output ^bytes body)
        (.flush ^java.io.OutputStream output)
        true))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} request [lines]
  (when-let [[_ method target] (and lines (re-matches #"(GET|POST) (/v1/[!-~]+) HTTP/1\.1" (first lines)))]
    (let [headers (mapv pair (rest lines))
          fields (when (every? some? headers) (reduce collect {} headers))
          size (when (and fields (permitted? fields)) (length-of method fields))]
      (when size [{:method method :target target :headers headers} size]))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} receive!
  "Read one local HTTP/1.1 request or return a refusal status. Supply a
   deadline-bound stream and always close the connection after the reply.
   Preserve every field occurrence for the signed reader. Never forward."
  [limit input]
  (if-let [[raw size] (when (and (pos-int? limit) (< limit Integer/MAX_VALUE) (instance? InputStream input))
                        (request (lines! input)))]
    (if (> size limit)
      413
      (let [bytes (.readNBytes ^InputStream input (int size))]
        (if (= size (alength bytes))
          (assoc raw :body (ByteArrayInputStream. bytes))
          400)))
    400))

(comment (receive! 4096 (ByteArrayInputStream. (byte-array 0))))
