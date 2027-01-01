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
(ns ai.miniforge.sandbox-http.clone-access
  "API surface class 1. Check live source and destination identities under both service fences."
  (:require
   [ai.miniforge.sandbox-http.orders-access :as access]
   [ai.miniforge.sandbox-http.orders-installation :as installation]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} same-allocation? [current? {:keys [service spec]} side]
  (let [{:keys [credential-pin binding]} spec
        ticket (:ticket binding)
        scope (select-keys ticket [:tenant :target :operation :run :environment :generation])]
    (and (= ticket (:ticket side)) (= (:credential-digest side) (:verifier credential-pin))
         (= credential-pin (installation/lookup! (:installation service) scope))
         (current?)
         (= (:storage-id side) ((:storage! service) binding (:pod spec))))))

(defn ^{:stratum 0} current? [{:keys [source destination operation] :as pair}]
  (let [origin (:service source)
        target (:service destination)
        held? #(and (access/held? (:fence origin)) (access/held? (:fence target)) (access/unchanged? pair))]
    (and (held?) (access/running? origin {:operation operation})
         (held?) (access/running? origin (get-in source [:spec :binding :ticket]))
         (held?) (access/running? target (get-in destination [:spec :binding :ticket]))
         (held?))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} pinned? [{:keys [source destination] :as pair} request]
  (let [live? #(current? pair)]
    (and (live?) (same-allocation? live? source (:source request))
         (live?) (same-allocation? live? destination (:destination request)) (live?)
         (access/time-left? pair) (access/held? (get-in source [:service :fence]))
         (access/held? (get-in destination [:service :fence])) (access/unchanged? pair))))

(defn- ^{:stratum 1} guarded [pair {:keys [service]} peer]
  (let [allowed? (fn [action binding pod]
                   (and (current? pair) (true? ((:allowed? service) action binding pod)) (current? pair)))]
    (assoc service :authority pair :peer-fence (get-in peer [:service :fence]) :allowed? allowed?)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} allocations? [{:keys [source destination] :as pair} request action]
  (and (current? pair)
       (some? (access/current! (guarded pair source destination) (:spec source) :read))
       (current? pair)
       (some? (access/current! (guarded pair destination source) (:spec destination) action))
       (pinned? pair request)))

(defn ^{:stratum 2} permitted? [{:keys [source destination authorized? operation] :as pair} request action binding pod]
  (let [target (:service destination)
        live? #(current? pair)
        original (guarded pair source destination)]
    (and (uuid? operation)
         (not= operation (get-in request [:source :ticket :operation]))
         (not= operation (get-in request [:destination :ticket :operation]))
         (live?) (true? ((:allowed? target) action binding pod))
         (live?) (some? (access/current! original (:spec source) :read))
         (pinned? pair request) (true? (authorized? operation :read-source request))
         (live?) (true? (authorized? operation :create-destination request))
         (live?) (true? (authorized? operation action request)) (live?)
         (some? (access/permitted? original (:spec source) :read)) (live?)
         (true? ((:allowed? target) action binding pod)) (pinned? pair request))))
