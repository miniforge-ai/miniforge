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
(ns stratum.wire
  "One length-prefixed canonical JSON value per direction, with no path or option fields."
  (:require [cheshire.core :as json]
            [stratum.policy :as policy])
  (:import [java.io DataInputStream DataOutputStream]
           [java.nio ByteBuffer]
           [java.nio.channels Channels]
           [java.nio.charset StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} split-reply
  "The parser cannot fit its result. Only smaller groups may be retried."
  ["split"])

(def ^{:stratum 0} encoding
  "Read and write source in the wire encoding on both sides, even on non-UTF-8 hosts."
  (.name StandardCharsets/UTF_8))

(defn ^{:stratum 0} check! [ok tag]
  (when-not ok (throw (ex-info (str tag) {:type tag}))))

(defn- ^{:stratum 0} valid-issue? [files [idx line col rule :as issue]]
  (and (vector? issue) (= issue [idx line col rule])
       (every? string? issue)
       (every? #(re-matches #"[0-9]+" %) [idx line col])
       (< (parse-long idx) files)
       (re-matches #"SL[0-9]+" rule)))

(defn- ^{:stratum 0} valid-fixes? [files fixed]
  (and (vector? fixed) (= files (count fixed)) (every? string? fixed)))

(defn- ^{:stratum 0} encode [value]
  (.getBytes (json/generate-string value) StandardCharsets/UTF_8))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} append-source [limit count-limit header [size groups] [_ body :as source]]
  (let [group (peek groups)
        length (alength ^bytes (encode body))
        single (+ header length)
        delimiter (if (seq group) 1 0)
        total (+ size delimiter length)]
    (check! (<= single limit) :stratum/frame-size)
    (if (or (> total limit) (= count-limit (count group)))
      [single (conj groups [source])]
      [total (conj (pop groups) (conj group source))])))

(defn ^{:stratum 1} request! [[fix? contents :as request]]
  (check! (and (vector? request) (= request [fix? contents])
               (boolean? fix?) (vector? contents)
               (<= 1 (count contents) (:stratum/batch-files @policy/settings))
               (every? string? contents))
          :stratum/invalid-request)
  request)

(defn ^{:stratum 1} response! [fix? files [exit issues fixed :as response]]
  (check! (and (vector? response) (= response [exit issues fixed])
               (vector? issues) (every? (partial valid-issue? files) issues)
               (= exit (if (seq issues) 1 0))
               (if fix? (valid-fixes? files fixed) (nil? fixed)))
          :stratum/invalid-response)
  response)

(defn ^{:stratum 1} send! [socket direction value]
  (let [out (DataOutputStream. (Channels/newOutputStream socket))
        payload (encode value)
        limit (:stratum/max-frame-bytes @policy/settings)
        data (if (and (= :reply direction) (> (alength ^bytes payload) limit)) (encode split-reply) payload)
        size (alength data)]
    (check! (<= size limit) :stratum/frame-size)
    (.writeInt out size)
    (.write out data)
    (.flush out)))

(defn- ^{:stratum 1} decode! [data]
  (let [decoder (.newDecoder StandardCharsets/UTF_8)
        body (str (.decode decoder (ByteBuffer/wrap data)))
        value (json/parse-string-strict body)]
    (check! (= body (json/generate-string value)) :stratum/invalid-frame)
    value))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} batches
  "Count the enclosing JSON arrays and commas as well as each escaped UTF-8 source."
  [fix? sources]
  (let [{:stratum/keys [batch-files max-frame-bytes]} @policy/settings
        header (alength ^bytes (encode [fix? []]))
        add (partial append-source max-frame-bytes batch-files header)]
    (check! (seq sources) :stratum/no-files)
    (second (reduce add [header [[]]] sources))))

(defn ^{:stratum 2} receive! [socket]
  (let [in (DataInputStream. (Channels/newInputStream socket))
        size (.readInt in)]
    (check! (<= 1 size (:stratum/max-frame-bytes @policy/settings)) :stratum/frame-size)
    (let [data (byte-array size)]
      (.readFully in data)
      (decode! data))))
