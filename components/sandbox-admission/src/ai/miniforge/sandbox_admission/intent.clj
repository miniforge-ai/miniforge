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
(ns ai.miniforge.sandbox-admission.intent
  "Immutable identity for one standalone create request."
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.tenancy.interface :as tenancy])
  (:import
   (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} plain? [v]
  (and (map? v) (not (record? v)) (not (sorted? v))))

(def ^{:stratum 0} Reference [:and :string [:re #"\A[a-zA-Z0-9_-]{1,256}\z"]])

(defn ^{:stratum 0} key-for [{:keys [principal caller]} request]
  [:sandbox/standalone (:principal/tenant-id principal) caller :sandbox/create (:key request)])

(defn ^{:stratum 0} fingerprint [identity request]
  (let [value [:sandbox/standalone :sandbox/create identity request]
        bytes (signing/canonical-bytes value)]
    (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") bytes)))))

(defn ^{:stratum 0} actor [{:keys [principal session caller]}]
  {:tenant (:principal/tenant-id principal) :principal (:principal/id principal) :session session :caller caller})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Request
  [:and [:fn (complement record?)]
   [:map {:closed true}
    [:key [:and :string [:re #"\A[a-zA-Z0-9_-]{1,128}\z"]]] [:version [:= "1.0"]]
    [:plan-ref Reference] [:plan-digest [:and :string [:re #"\A[0-9a-f]{64}\z"]]]]])

(def ^{:stratum 1} Context
  [:and
   [:map {:closed true}
    [:principal tenancy/Principal] [:caller Reference] [:session :uuid] [:checker fn?]
    [:requested-at {:optional true} [:fn #(instance? java.time.Instant %)]]
    ;; The relationship checker budgets the whole snapshot before walking bindings.
    [:snapshot [:map [:revision pos-int?] [:mapping-revision pos-int?] [:controllers :map]]]
    [:targets {:optional true} [:map {:closed true} [:plan [:map [:project :uuid] [:definition :uuid] [:dataset :uuid]]]
                                [:project :map] [:definition :map] [:dataset :map]]]]
   ;; A sorted map can reject an incompatible key. Only look up the actual actor.
   [:fn (fn [{:keys [principal snapshot]}]
          (try ((some-fn nil? uuid?) (get (:controllers snapshot) (:principal/id principal)))
               (catch ClassCastException _ false)))]])

(defn ^{:stratum 1} queued [{:keys [snapshot] :as context} request]
  (let [identity (actor context)
        objects (select-keys (get-in context [:targets :plan]) [:project :definition :dataset])
        base {:domain :sandbox/standalone :action :sandbox/create :phase :queued
              :operation-id (random-uuid) :task-id (random-uuid)
              :environment-run (random-uuid) :environment-task (random-uuid)
              :attempt 1 :correlation (random-uuid) :actor identity :request request :objects objects
              :person (get-in snapshot [:controllers (:principal identity)])
              :mapping-revision (:mapping-revision snapshot) :revision (:revision snapshot)
              :digest (fingerprint identity [request objects])}
        row (cond-> base (:requested-at context) (assoc :requested-at (str (:requested-at context))))]
    (assoc row :checksum (fingerprint :immutable-record row))))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Record
  [:map {:closed true}
   [:domain [:= :sandbox/standalone]] [:action [:= :sandbox/create]] [:phase [:= :queued]]
   [:requested-at {:optional true} :string]
   [:operation-id :uuid] [:task-id :uuid] [:environment-run :uuid] [:environment-task :uuid]
   [:attempt [:= 1]] [:correlation :uuid] [:request Request]
   [:objects [:map {:closed true} [:project :uuid] [:definition :uuid] [:dataset :uuid]]]
   [:actor [:map {:closed true} [:tenant :uuid] [:principal :uuid] [:session :uuid] [:caller Reference]]]
   [:person :uuid] [:digest :string] [:checksum :string] [:mapping-revision pos-int?] [:revision pos-int?]])
