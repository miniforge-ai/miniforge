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
  "Reading the fields a browser sent."
  (:require
   [clojure.string :as str]
   [malli.core :as m]
   [malli.transform :as mt])
  (:import
   [java.net URLDecoder]
   [java.nio.charset StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} decoded [text]
  (try (URLDecoder/decode ^String text StandardCharsets/UTF_8)
       (catch IllegalArgumentException _ nil)))

(defn ^{:stratum 0} accepted
  "`form`'s fields as `shape` types them, unlisted fields dropped; nil when
   one is missing or wrong."
  [shape form]
  (let [value (m/decode shape form (mt/transformer mt/strip-extra-keys-transformer mt/string-transformer))]
    (when (m/validate shape value) value)))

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
