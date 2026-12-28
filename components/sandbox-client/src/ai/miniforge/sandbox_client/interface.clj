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
(ns ai.miniforge.sandbox-client.interface
  "API surface class 2. First-party local Sandbox requests."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.identity-federation.interface :as identity]
   [ai.miniforge.sandbox-client.request :as request]
   [ai.miniforge.sandbox-lifecycle.interface :as lifecycle])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} payload [path token limit body]
  (when (and (bytes? body) (<= (alength ^bytes body) limit))
    (let [copy (aclone ^bytes body)]
      (when-not (anomaly/anomaly? (lifecycle/decode-mutation path [token] limit copy)) copy))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} prepare [owner sign now limit command]
  (when (and (map? owner) (not (sorted? owner)) (not (record? owner))
             (= 2 (count owner)) (request/reference? (:caller owner)) (uuid? (:principal owner))
             (instance? Instant now) (<= 0 (.getEpochSecond ^Instant now) 999999999999)
             (pos-int? limit) (vector? command) (<= 1 (count command) 4))
    (let [stamp (str (.getEpochSecond ^Instant now))]
      (if-let [path (request/read-path command)]
        (request/prepare owner sign stamp path (byte-array 0) nil (#{:inspect :activity :status :events} (first command)))
        (when-let [path (request/write-path command)]
          (let [token (peek (pop command))]
            (when-let [copy (payload path token limit (peek command))]
              (request/prepare owner sign stamp path copy token false))))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} request
  "Sign a typed local read or a versioned mutation. Nil refuses.
   Supply the protected credential, current instant and deployed byte limit.
   Send once without redirects to the trusted local service. Keep the
   returned signed material private. Re-sign each explicit retry."
  [owner credential now limit command]
  (when (and (string? credential) (re-matches #"\A[0-9a-f]{64}\z" credential))
    (prepare owner #(caller/request-signature credential %) now limit command)))

(defn ^{:stratum 2} enrolled-request
  "Trusted enrollment and protected key path only. Re-sign each request.
   Never accept caller-controlled destinations or redirects."
  [enrollment path now limit command]
  (when (and (map? enrollment) (not (sorted? enrollment))
             (map? (:identity/principal enrollment)) (not (sorted? (:identity/principal enrollment))))
    (let [owner {:principal (get-in enrollment [:identity/principal :principal/id])
                 :caller (:identity/caller enrollment)}]
      (prepare owner #(identity/sign-local enrollment path %) now limit command))))
