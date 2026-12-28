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
(ns ai.miniforge.sandbox-lifecycle.command
  "Closed N5 v1 command schemas. Resolve names and check authority separately."
  (:require
   [clojure.string :as str]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import (java.util Base64)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} Ref [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]])

(def ^{:private true :stratum 0} Counter [:int {:min 0 :max 9007199254740991}])

(def ^{:private true :stratum 0} Positive [:int {:min 1 :max 9007199254740991}])

(def ^{:private true :stratum 0} Name [:and :string [:fn (complement str/blank?)]])

(defn- ^{:stratum 0} padded? [value]
  (try+
    (= value (.encodeToString (Base64/getEncoder) (.decode (Base64/getDecoder) ^String value)))
    (catch IllegalArgumentException _ false)))

(defn- ^{:stratum 0} relative? [value]
  ;; Lexical only. The actual writer must enforce confinement at use.
  (and (not (str/blank? value)) (not (re-find #"[\\\x00]|\A[A-Za-z]:" value))
       (not-any? #{"" "." ".."} (str/split value #"/" -1))))

(defn- ^{:stratum 0} argv? [args]
  (and (seq args) (not (str/blank? (first args))) (not-any? #(str/includes? % "\u0000") args)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} bodies
  {"plans" [[:project Ref] [:definition [:and :string [:re #"\A[^:/\s]+/[^:/\s]+\z"]]] [:definitionVersion Name]]
   "environments" [[:planRef Ref] [:planDigest [:and :string [:re #"\A[a-f0-9]{64}\z"]]]]
   "cancel" [[:operationRevision Counter]]
   "reset" [[:confirm [:= true]]]
   "clone" [[:destinationProject Ref]]
   "exec" [[:argv [:and [:vector :string] [:fn argv?]]]]
   "write-file" [[:path [:and :string [:fn relative?]]] [:content [:and :string [:fn padded?]]]]
   "preview" [[:lifetimeSeconds Positive]]
   "revoke-preview" [[:previewId Ref]]
   "destroy" [[:confirm [:= true]]]})

(defn- ^{:stratum 1} validator [[op fields]]
  (let [args (into [:map {:closed true}] (map (fn [[k schema]] [(name k) schema])) fields)
        schema (cond-> [:map {:closed true} ["version" [:= "1.0"]] ["arguments" args]]
                 (not (#{"plans" "environments" "cancel"} op))
                 (conj ["expectedRevision" Counter])
                 (#{"reset" "clone" "exec" "write-file" "preview"} op)
                 (conj ["leaseId" Ref] ["leaseGeneration" Positive]))]
    [op (m/validator schema)]))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} validators (into {} (map validator) bodies))
