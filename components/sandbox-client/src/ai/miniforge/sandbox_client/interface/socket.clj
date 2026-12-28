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
(ns ai.miniforge.sandbox-client.interface.socket
  "API surface class 2. Local signed-client transport."
  (:require
   [ai.miniforge.sandbox-client.socket :as socket]
   [malli.core :as m])
  (:import (java.nio.file Path)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} valid?
  (let [auth [[:tuple [:= "X-Miniforge-Caller"] [:re #"\A[A-Za-z0-9_-]{1,256}\z"]]
              [:tuple [:= "X-Miniforge-Principal"] [:re #"\A[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\z"]]
              [:tuple [:= "X-Miniforge-Timestamp"] [:re #"\A[0-9]{1,12}\z"]]
              [:tuple [:= "X-Miniforge-Signature"] [:re #"\A[0-9a-f]{64}\z"]]]
        read-headers (into [:tuple] auth)
        event (conj read-headers [:= ["Sandbox-Event-Version" "1.0"]])
        write-headers (conj read-headers [:= ["Content-Type" "application/json"]]
                            [:tuple [:= "Idempotency-Key"] [:re #"\A[A-Za-z0-9_-]{1,128}\z"]])]
    (m/validator [:and
                  [:map {:closed true}
                   [:method [:enum "GET" "POST"]]
                   [:target [:re #"\A/v1/[A-Za-z0-9_/?=-]{1,1024}\z"]]
                   [:headers vector?]
                   [:body bytes?]]
                  [:or
                   [:map [:method [:= "GET"]] [:headers [:or read-headers event]] [:body [:fn #(zero? (alength ^bytes %))]]]
                   [:map [:method [:= "POST"]] [:headers write-headers] [:body [:fn #(pos? (alength ^bytes %))]]]]])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} exchange!
  "Supply a trusted socket in a protected private directory, I/O deadline
   in milliseconds, byte limit and request from the enrolled client.
   Use only under trusted ancestors and ACLs. A missing reply may follow
   delivery. Never retry here."
  [path ms limit request]
  (try
    (when (and (instance? Path path) (pos-int? ms) (<= ms Integer/MAX_VALUE)
               (pos-int? limit) (< limit (- Integer/MAX_VALUE 257))
               (map? request) (not (sorted? request)) (not (record? request))
               (not (.isInterrupted (Thread/currentThread)))
               (valid? request) (<= (alength ^bytes (:body request)) limit))
      (socket/exchange! path ms limit (update request :body aclone)))
    (catch InterruptedException _ (.interrupt (Thread/currentThread)) nil)
    (catch Exception _ nil)))
