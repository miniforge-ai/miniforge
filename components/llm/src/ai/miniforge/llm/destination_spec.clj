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
(ns ai.miniforge.llm.destination-spec
  "Credential-free inputs for Ariadne §§13.2 and 13.6."
  (:require
   [ai.miniforge.policy-clause.interface :as clause]
   [slingshot.slingshot :refer [try+]])
  (:import [java.net URI URISyntaxException]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Moment [:fn #(instance? Instant %)])

(def ^{:stratum 0} Target
  [:map {:closed true}
   [:tenant-id :uuid]
   [:binding-id :uuid]
   [:account-ref :uuid]
   [:backend simple-keyword?]
   [:model [:re #"\A[A-Za-z0-9][A-Za-z0-9._:/-]*\z"]]
   [:capability-version [:re #"\A[A-Za-z0-9][A-Za-z0-9._:@/-]*\z"]]])

(defn- ^{:stratum 0} credential-free-url? [value]
  (try+
    (let [uri (URI. ^String value)
          port (.getPort uri)
          max-tcp-port 65535]
      (and (#{"http" "https"} (.getScheme uri))
           (.getHost uri)
           (or (= -1 port) (<= 1 port max-tcp-port))
           (nil? (.getRawUserInfo uri))
           (nil? (.getRawQuery uri))
           (nil? (.getRawFragment uri))
           (= uri (.normalize uri))
           (boolean (re-matches #"[A-Za-z0-9._~:/-]*" (.getRawPath uri)))))
    (catch URISyntaxException _ false)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ModelBinding
  [:map {:closed true}
   [:target Target]
   [:revision pos-int?]
   [:provider-revision pos-int?]
   [:valid-from Moment]
   [:valid-until Moment]])

(def ^{:stratum 1} Provider
  [:map {:closed true}
   [:revision pos-int?]
   [:verification-ref :uuid]
   [:valid-from Moment]
   [:valid-until Moment]
   [:endpoint [:and :string [:fn credential-free-url?]]]
   [:route [:or
            [:tuple [:= :direct] clause/Processor]
            [:tuple [:= :intermediary] clause/Processor [:vector {:min 1} clause/Processor]]]]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} DestinationDescriptor
  [:map {:closed true} [:binding ModelBinding] [:provider Provider]])

(comment
  DestinationDescriptor)
