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
(ns ai.miniforge.sandbox-admin.request
  "Reading a browser request: its form fields, and whether a change came from
   one of this portal's own pages."
  (:require
   [clojure.string :as str]
   [malli.core :as m]
   [malli.transform :as mt])
  (:import
   [java.net URLDecoder]
   [java.nio.charset StandardCharsets]
   [java.security MessageDigest]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} decoded [text]
  (try (URLDecoder/decode ^String text StandardCharsets/UTF_8)
       (catch IllegalArgumentException _ nil)))

(defn- ^{:stratum 0} same-text? [left right]
  (MessageDigest/isEqual (.getBytes (str left) StandardCharsets/UTF_8) (.getBytes (str right) StandardCharsets/UTF_8)))

(defn ^{:stratum 0} accepted
  "`form`'s fields as `shape` types them, unlisted fields dropped; nil when
   one is missing or wrong."
  [shape form]
  (let [value (m/decode shape form (mt/transformer mt/strip-extra-keys-transformer mt/string-transformer))]
    (when (m/validate shape value) value)))

(defn ^{:stratum 0} own-origin?
  "True when a browser says one of this portal's pages sent the request."
  [origin {:keys [headers]}]
  (= origin (get headers "origin")))

(defn- ^{:stratum 0} body-text [body limit]
  (let [bytes (cond
                (string? body) (.getBytes ^String body StandardCharsets/UTF_8)
                (instance? java.io.InputStream body) (.readNBytes ^java.io.InputStream body (inc limit)))]
    (when (and bytes (<= (alength ^bytes bytes) limit)) (String. ^bytes bytes StandardCharsets/UTF_8))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} fields
  "The `name=value` pairs of `text` by keyword; nil when one is malformed or a
   name repeats, so no value is ever chosen between two."
  [text]
  (if (str/blank? text)
    {}
    (reduce (fn [found part]
              (let [[k v] (map decoded (str/split part #"=" 2))]
                (if (and k v (not (contains? found (keyword k)))) (assoc found (keyword k) v) (reduced nil))))
            {} (str/split text #"&"))))

(defn ^{:stratum 1} own-page?
  "True when a change was sent by a page of this portal in this session: its
   Origin is the portal's and its form carries the session's token."
  [origin session req form]
  (and (own-origin? origin req)
       (seq (:csrf-token session))
       (same-text? (:csrf-token session) (:csrf form))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} form
  "The fields of a form of at most `limit` bytes, else nil."
  [{:keys [body]} limit]
  (some-> (body-text body limit) fields))
