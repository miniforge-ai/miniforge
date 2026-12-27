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
(ns ai.miniforge.identity-federation.source
  "Simulate the trusted harness recording signed source responses."
  (:require
   [ai.miniforge.runtime-signing.interface :as signing])
  (:import
   (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} tenant (random-uuid))

(def ^{:stratum 0} evaluation (random-uuid))

(def ^{:stratum 0} issuer "https://identity.example.invalid")

(def ^{:stratum 0} secondary "https://other.example.invalid")

(def ^{:stratum 0} subject "enrolled")

(def ^{:stratum 0} custody (signing/memory-custody))

(defn ^{:stratum 0} assertion [source claims]
  {:claims claims :signature (signing/sign source [:sandbox/assignment-v1 claims])})

(defn ^{:stratum 0} confirmed
  ([seen proof] (confirmed seen ((juxt :issuer :subject) (:claims proof)) proof))
  ([seen source proof]
   (let [hash (.digest (MessageDigest/getInstance "SHA-256") (signing/canonical-bytes proof))]
     (assoc-in seen [:sources source :assertion-sha256] (apply str (map #(format "%02x" %) hash))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} facts
  {:issuer issuer :subject subject :audience "orders" :tenant tenant
   :revision 7 :issued 100 :expires 150 :groups #{"developers"} :complete? true})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} observation
  (confirmed {:now 110 :revision 3 :sources {[issuer subject] {:watermark 7 :confirmed-at 110 :confirmed-for evaluation}}}
             (assertion custody facts)))
