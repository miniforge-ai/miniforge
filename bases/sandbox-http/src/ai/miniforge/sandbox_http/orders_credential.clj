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
(ns ai.miniforge.sandbox-http.orders-credential
  "API surface class 1. Private application credentials for local orders."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-http.orders-custody :as custody]
   [ai.miniforge.sandbox-http.orders-shape :as shape]
   [ai.miniforge.sandbox-http.response :as response]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} header [scope]
  (let [ids [:tenant :target :operation :run :environment]]
    (when (and (response/plain? scope) (= (set (conj ids :generation)) (set (keys scope)))
               (= 1 (:generation scope)) (every? uuid? (map scope ids)))
      (str "orders-v1/1/" (str/join "/" (map scope ids)) "\n"))))

(defn- ^{:stratum 0} withhold [throwable]
  (let [fatal (cleanup/fatal-cause throwable)]
    (cond
      (instance? Error fatal) (throw fatal)
      (instance? InterruptedException fatal) (.interrupt (Thread/currentThread)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} access! [root scope action!]
  (try+
    (when-let [prefix (header scope)]
      (when-let [path (custody/location root scope)]
        (when-not (.isInterrupted (Thread/currentThread))
          (action! path prefix))))
    (catch Object _ (withhold (:throwable &throw-context)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} issue!
  "Before first allocation, under the local service fence, supply the
   dedicated private root and authenticated allocation scope. Protect the
   root, ancestors and ACLs against replacement or access by other actors.
   Return only the private fixture verifier. Retain it in protected state.
   A lost result withholds allocation. Never replace an existing file."
  [root scope]
  (access! root scope
           (fn [path prefix]
             (let [proof (custody/fresh)]
               (when (and (custody/publish! path prefix proof)
                          (= proof (custody/confirmed! path prefix)))
                 (custody/verifier proof))))))

(defn ^{:stratum 2} invoke!
  "Supply the same protected root, scope and pinned verifier. Pass the
   proof only to the trusted synchronous driver under the service fence.
   The driver must authorize the handoff and return only its safe result."
  [root scope pin driver!]
  (when (and (shape/digest? pin) (fn? driver!))
    (access! root scope
             (fn [path prefix]
               (when-let [proof (custody/confirmed! path prefix)]
                 (when (and (= pin (custody/verifier proof)) (not (.isInterrupted (Thread/currentThread))))
                   (driver! proof)))))))

(comment (header {}))
