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
(ns ai.miniforge.identity-federation.evidence
  "Check all enrolled sources, including those which may supply denials."
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [clojure.set :as set]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.charset CharacterCodingException)
   (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} source-id (comp (juxt :issuer :subject) :claims))

(defn- ^{:stratum 0} separate-issuers? [sources]
  ;; Check the entire enrollment, including keys retained across rotation.
  (let [bindings (for [[[issuer _] trust] sources
                       [id custody] (:verification-keys trust)]
                   [id issuer custody])]
    (and (every? (fn [[id _ custody]] (= id (protocol/key-id custody))) bindings)
         (= (count (set (map first bindings)))
            (count (set (map (juxt first second) bindings)))))))

(defn- ^{:stratum 0} digest [assertion]
  (try+
    (let [bytes (signing/canonical-bytes assertion)]
      (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") bytes))))
    (catch CharacterCodingException _ nil)
    (catch IllegalArgumentException _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify-source
  [tenant {:keys [now evaluation]} {:keys [verification-keys audience allowed max-age require-current? require-elevation?]}
   {:keys [confirmed-at watermark confirmed-for assertion-sha256]} {:keys [claims signature] :as proof}]
  (let [{:keys [issued expires elevated-until revision groups]} claims
        custody (get (into {} verification-keys) (:signature/key-id signature))
        end (min expires (or elevated-until expires) (+' issued max-age))]
    (when (and (= tenant (:tenant claims)) (= audience (:audience claims))
               (= watermark revision) (<= issued confirmed-at now) (< now end)
               (or (= evaluation confirmed-for) (not require-current?))
               (or (not require-elevation?) (some? elevated-until))
               (set/subset? groups (into #{} allowed))
               custody (signing/signed? custody [:sandbox/assignment-v1 claims] signature)
               (= assertion-sha256 (digest proof)))
      {:tenant tenant :audience audience
       :revision revision :watermark watermark :issued issued :expires end
       :confirmed-at confirmed-at :confirmed-for confirmed-for :assertion-sha256 assertion-sha256
       :complete? true :groups groups})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} verify-all [enrollment observation assertions]
  (let [expected (:sources enrollment)
        actual (into {} (map (juxt source-id identity)) assertions)
        tenant (get-in enrollment [:identity :identity/tenant :tenant/id])]
    (when (and (separate-issuers? expected) (= (count assertions) (count actual))
               (= (set (keys expected)) (set (keys actual)) (set (keys (:sources observation)))))
      (let [basis (into {} (map (fn [[id trust]]
                                  [id (verify-source tenant observation trust
                                                     (get-in observation [:sources id]) (actual id))]))
                        expected)]
        ;; Elevation may be vetoed by any enrolled source.
        (when (and (every? some? (vals basis))
                   (or (not-any? #(get-in % [:claims :elevated-until]) assertions)
                       (every? #(= (:evaluation observation) (:confirmed-for %)) (vals basis))))
          basis)))))
