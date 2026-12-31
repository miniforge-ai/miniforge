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
(ns ai.miniforge.sandbox-lifecycle.cursor
  "Local operation replay. Only the position and public signature travel
   with the client. Rebuild the binding from the current authorized read."
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.charset StandardCharsets)
   (java.util Base64)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} Id
  [:and :string [:re #"\A[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\z"]])

(def ^{:private true :stratum 0} form
  #"\A(0|[1-9][0-9]{0,15}):([0-9a-f]{32}):([0-9a-f]{64})\z")

(defn- ^{:stratum 0} encode [^String text]
  (.encodeToString (.withoutPadding (Base64/getUrlEncoder)) (.getBytes text StandardCharsets/US_ASCII)))

(defn- ^{:stratum 0} valid-position? [n]
  (and (int? n) (<= 0 n 9007199254740991)))

(defn- ^{:stratum 0} plain? [x]
  (and (map? x) (not (record? x)) (not (sorted? x))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} binding?
  (m/validator
   [:and [:fn #(and (plain? %) (plain? (:stream %)))]
    [:map {:closed true}
     [:stream [:map {:closed true} ["version" [:= "1.0"]] ["tenantId" Id] ["operationId" Id]]]
     [:caller [:and :string [:re #"\A[a-zA-Z0-9_-]{1,256}\z"]]] [:principal :uuid]
     [:authorization [:and :string [:re #"\A[0-9a-f]{64}\z"]]]]]))

(defn- ^{:stratum 1} decode [token]
  (when (and (string? token) (<= 132 (count token) 152))
    (try+
      (let [bytes (.decode (Base64/getUrlDecoder) ^String token)
            text (String. ^bytes bytes StandardCharsets/US_ASCII)]
        (when (= token (encode text)) (re-matches form text)))
      (catch IllegalArgumentException _ nil))))

(defn- ^{:stratum 1} token-for [custody statement position]
  (let [{:signature/keys [key-id value]} (signing/sign custody statement)
        text (str position ":" key-id ":" value)]
    (when (re-matches form text) (encode text))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} activity [custody scope visible position]
  (token-for custody [:sandbox/activity-v1 scope (subvec visible 0 position)] position))

(defn ^{:stratum 2} issue [custody context position]
  (when (and (binding? context) (valid-position? position))
    (token-for custody [:sandbox/replay-v1 context position] position)))

(defn ^{:stratum 2} verify [custody context token]
  (when-let [[_ n id value] (decode token)]
    (let [position (parse-long n)]
      (when (and (valid-position? position) (binding? context)
                 (signing/signed? custody [:sandbox/replay-v1 context position]
                                  {:signature/key-id id :signature/value value}))
        position))))

(defn ^{:stratum 2} resume-activity [custody scope visible token]
  (let [[_ n id value] (decode token)
        position (when n (parse-long n))
        result (when (and position (<= position (count visible)))
                 (signing/check custody [:sandbox/activity-v1 scope (subvec visible 0 position)]
                                {:signature/key-id id :signature/value value}))]
    (cond
      (true? result) position
      (or (false? result) (nil? result)) nil
      :else :unavailable)))
