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
(ns ai.miniforge.model-gateway.redact-test
  (:require
   [ai.miniforge.model-gateway.redact :as redact]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.util Base64)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} fake-value
  "A visibly fake credential in the Anthropic key alphabet."
  (str "sk-ant-api03-FAKE-TEST-VALUE-" (str/join (repeat 7 "notarealkey0"))))

(def ^{:stratum 0} fake-token "FAKEtokenFAKEtokenFAKEtokenFAKEtokenFAKEtok")

(defn- ^{:stratum 0} split-points
  "Split positions in `whole` for a form of length `n` at offset `off`: each
   of the form's first and last four bytes, and every seventh between."
  [whole off n]
  (distinct (concat (range 1 (+ off 5))
                    (range off (+ off n) 7)
                    (range (+ off n -4) (count whole)))))

(defn- ^{:stratum 0} stream
  "Redacts `chunks` with the redactor `r`, then flushes, as the relay does."
  [r chunks]
  (let [[held out] (reduce (fn [[held acc] c]
                             (let [[held' out] (redact/step r held c)]
                               [held' (str acc out)]))
                           ["" ""]
                           chunks)]
    (str out (redact/redact r held))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} r (redact/redactor fake-value fake-token))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-every-form-is-replaced-by-the-token-form
  (doseq [[v t] (map vector
                     (redact/forms (.getBytes fake-value "UTF-8"))
                     (redact/forms (.getBytes fake-token "UTF-8")))
          :when v]
    (let [out (redact/redact r (str "before " v " after"))]
      (is (not (str/includes? out v)))
      (is (str/includes? out t)))))

(deftest ^{:stratum 2} test-base64-echo-at-each-offset-loses-the-value
  (let [middle (subs fake-value 3 (- (count fake-value) 3))]
    (doseq [[encoder decoder] [[(Base64/getEncoder) (Base64/getDecoder)]
                               [(Base64/getUrlEncoder) (Base64/getUrlDecoder)]
                               [(.withoutPadding (Base64/getEncoder)) (Base64/getDecoder)]]
            prefix  ["" "a" "ab" "abc"]
            :let    [text    (str prefix fake-value "tail")
                     encoded (.encodeToString encoder (.getBytes text "UTF-8"))
                     out     (redact/redact r (str "{\"echo\":\"" encoded "\"}"))
                     echoed  (second (re-find #"\"echo\":\"([^\"]*)\"" out))
                     decoded (String. (.decode decoder ^String echoed) "ISO-8859-1")]]
      (is (not (str/includes? out encoded)) (str "prefix " (count prefix)))
      (is (not (str/includes? decoded middle)) (str "prefix " (count prefix))))))

(deftest ^{:stratum 2} test-hex-echo-in-either-case-is-replaced
  (let [h (str/join (map #(format "%02x" (int %)) fake-value))]
    (doseq [form [h (str/upper-case h)]]
      (is (not (str/includes? (redact/redact r form) form))))))

(deftest ^{:stratum 2} test-text-that-cannot-begin-a-form-is-not-held
  (testing "a server-sent event goes out whole, so streams are not buffered"
    (is (= ["" "data: {\"type\":\"ping\"}\n\n"]
           (redact/step r "" "data: {\"type\":\"ping\"}\n\n"))))
  (testing "a possible start of the value is held until it is decided"
    (let [[held out] (redact/step r "" (str "ok " (subs fake-value 0 10)))]
      (is (= "ok " out))
      (is (= (subs fake-value 0 10) held)))))

(deftest ^{:stratum 2} test-a-form-split-across-chunks-is-still-replaced
  (doseq [v (remove nil? (redact/forms (.getBytes fake-value "UTF-8")))
          :let [whole (str "data: x" v "y\n\n")]
          i (split-points whole 7 (count v))]
    (let [out (stream r [(subs whole 0 i) (subs whole i)])]
      (is (= (redact/redact r whole) out) (str "split at " i))
      (is (not (str/includes? out v))))))
