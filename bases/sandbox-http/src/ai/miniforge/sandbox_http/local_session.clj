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
(ns ai.miniforge.sandbox-http.local-session
  "API surface class 1. Bind one protected operator credential to one local session."
  (:require
   [ai.miniforge.identity-federation.interface :as identity]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-client.interface.installation :as installation]
   [ai.miniforge.sandbox-http.orders-custody :as private-file]
   [ai.miniforge.sandbox-http.response :as response]
   [slingshot.slingshot :refer [try+]])
  (:import (java.time Instant) (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} held? [fence]
  (and (instance? ReentrantLock fence) (.isHeldByCurrentThread ^ReentrantLock fence)
       (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} local [{:keys [root approved]}]
  (let [installed (installation/read! root)]
    (when (and installed (response/plain? approved) (= approved (dissoc installed :endpoint :path :pins)))
      installed)))

(defn- ^{:stratum 0} pin! [path]
  (when-let [{:keys [proof] :as confirmed} (private-file/confirmed! path "")]
    (assoc (dissoc confirmed :proof) :verifier (private-file/verifier proof))))

(defn- ^{:stratum 0} authentic? [{:keys [approved custody clock]} record pin]
  (let [{:keys [session issued-at expires-at signature]} (when (response/plain? record) record)
        now (clock)]
    (and (response/plain? pin) (uuid? session)
         (= record {:session session :issued-at issued-at :expires-at expires-at :signature signature})
         (every? #(instance? Instant %) [issued-at now expires-at])
         (not (.isBefore ^Instant now issued-at)) (.isBefore ^Instant now expires-at)
         (signing/signed? custody [:sandbox/local-session-v1 approved pin session issued-at expires-at] signature))))

(defn- ^{:stratum 0} record-for [{:keys [approved custody]} issued-at expires-at pin]
  (let [session (random-uuid)
        signature (signing/sign custody [:sandbox/local-session-v1 approved pin session issued-at expires-at])]
    {:session session :issued-at issued-at :expires-at expires-at :signature signature}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} publish! [path]
  (let [proof (private-file/fresh)
        original (private-file/publish! path "" proof)
        pin (when original (pin! path))]
    (when (and pin (= original (select-keys pin [:device :inode]))
               (= (:verifier pin) (private-file/verifier proof)))
      pin)))

(defn- ^{:stratum 1} reopen! [{:keys [fence] :as ports} record]
  (try+
    (locking identity/local-credential-lock
      (let [{:keys [path] :as installed} (when (held? fence) (local ports))]
        (when (and path (authentic? ports record (pin! path))) installed)))
    (catch java.io.IOException _ nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} issue!
  "Under the authority lock, supply independently approved installation
   settings, trusted time and signing custody. Use a new private directory.
   Persist the returned record in the protected active-session registry
   before serving. Never adopt or replace a preexisting credential."
  [{:keys [fence clock] :as ports} expires-at]
  (try+
    (locking identity/local-credential-lock
      (let [issued-at (when (and (held? fence) (instance? Instant expires-at)) (clock))
            path (when (and (instance? Instant issued-at) (.isBefore ^Instant issued-at expires-at))
                   (:path (local ports)))
            pin (when (and path (held? fence)) (publish! path))
            record (when pin (record-for ports issued-at expires-at pin))]
        (when (and record (authentic? ports record pin)) record)))
    (catch java.io.IOException _ nil)))

(defn ^{:stratum 2} installation!
  "Build a local installation for capabilities/settings under the same fence.
   current? verifies the exact record against live registry and revocation
   state. Routes receive the session UUID and authenticated command and
   must authorize the requested action. Hold the fence through delivery."
  [{:keys [current? profiles routes] :as ports} record]
  (let [installed (reopen! ports record)]
    (when (and installed (fn? current?) (response/plain? routes) (every? fn? (vals routes)))
      (assoc installed :profiles profiles
             :current? (fn [owner] (and (= owner (:owner installed)) (held? (:fence ports))
                                        (true? (current? record)) (= installed (reopen! ports record))))
             :routes (update-vals routes #(partial % (:session record)))))))

(comment (held? nil))
