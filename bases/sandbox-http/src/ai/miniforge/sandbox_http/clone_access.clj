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

(defn- ^{:stratum 0} same-allocation? [{:keys [service spec]} side]
  (let [{:keys [credential-pin binding]} spec
        ticket (:ticket binding)
        scope (select-keys ticket [:tenant :target :operation :run :environment :generation])]
    (and (= ticket (:ticket side)) (= (:credential-digest side) (:verifier credential-pin))
         (= credential-pin (installation/lookup! (:installation service) scope))
         (access/held? (:fence service))
         (= (:storage-id side) ((:storage! service) binding (:pod spec))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} permitted? [{:keys [source destination authorized? operation]} request action binding pod]
  (let [target (:service destination)
        original (assoc (:service source) :peer-fence (:fence target))
        held? #(and (access/held? (:fence original)) (access/held? (:fence target)))]
    (and (held?) (uuid? operation)
         (not= operation (get-in request [:source :ticket :operation]))
         (not= operation (get-in request [:destination :ticket :operation]))
         (access/running? original {:operation operation})
         (held?) (true? ((:allowed? target) action binding pod))
         (held?) (some? (access/current! original (:spec source) :read))
         (held?) (same-allocation? source (:source request))
         (held?) (same-allocation? destination (:destination request))
         (held?) (true? (authorized? operation :read-source request))
         (held?) (true? (authorized? operation :create-destination request))
         (held?) (true? (authorized? operation action request)) (held?)
         (some? (access/permitted? original (:spec source) :read)) (held?)
         (access/running? original {:operation operation}) (held?))))
