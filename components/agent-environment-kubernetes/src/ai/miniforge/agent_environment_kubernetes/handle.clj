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
(ns ai.miniforge.agent-environment-kubernetes.handle
  "Binds an environment handle to the cluster and profile it was made under:
   its UID joins the cluster's UID (that of its kube-system namespace) to
   its namespace's UID, and its namespace records a hash of the provider
   profile."
  (:require
   [cheshire.core :as json]
   [clojure.walk :as walk])
  (:import
   (java.nio.charset StandardCharsets)
   (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} cluster-namespace
  "The namespace whose UID names a cluster. The API server refuses to
   delete it, so its UID lasts as long as the cluster does."
  "kube-system")

(def ^{:stratum 0} profile-annotation
  "The namespace annotation holding its profile hash; too long for a label."
  "miniforge.ai/profile-hash")

(def ^{:stratum 0} uid-shape
  "An environment UID: the cluster's UID, a slash, the namespace's UID.
   Kubernetes UIDs hold no slash."
  #"\A([^/]+)/([^/]+)\z")

(defn ^{:stratum 0} environment-uid
  "The environment UID, in the shape `uid-shape` reads."
  [cluster-uid namespace-uid]
  (str cluster-uid "/" namespace-uid))

(def ^{:stratum 0} probe-timing
  "The settings that time every service's readiness probe."
  [:kubernetes/probe-period-seconds :kubernetes/probe-timeout-seconds])

(defn- ^{:stratum 0} sorted-tree
  "`x` with every map sorted by key, so its JSON has one spelling."
  [x]
  (walk/postwalk #(if (map? %) (into (sorted-map) %) %) x))

(defn- ^{:stratum 0} sha256-hex
  [^String s]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256") (.getBytes s StandardCharsets/UTF_8))]
    (apply str (map #(format "%02x" (bit-and % 0xff)) digest))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} parts
  "`{:handle/cluster-uid s :handle/namespace-uid s}` for an environment
   UID; nil when `uid` names no cluster."
  [uid]
  (when-let [[_ cluster-uid namespace-uid] (re-matches uid-shape (str uid))]
    {:handle/cluster-uid cluster-uid :handle/namespace-uid namespace-uid}))

(defn ^{:stratum 1} profile-hash
  "SHA-256 of what shapes a pod at `isolation` under `settings`: the image,
   the keep-alive command, and that level's runtime placement. It includes
   any services in name order and their probe timing. JSON with sorted
   keys keeps the result stable across map order and printer settings.
   Nil when the level is not mapped."
  [settings isolation]
  (when-let [runtime (get-in settings [:kubernetes/runtimes isolation])]
    (let [node-selector (into (sorted-map) (:runtime/node-selector runtime))
          tolerations (sort-by (juxt :key :value) (:runtime/tolerations runtime))
          services (sort-by :service/name (:kubernetes/services settings))
          profile (cond-> (sorted-map "image" (:kubernetes/image settings)
                                      "keep-alive" (:kubernetes/keep-alive settings)
                                      "runtime-class" (:runtime/class runtime)
                                      "node-selector" node-selector)
                    (seq tolerations) (assoc "tolerations" (sorted-tree (vec tolerations)))
                    (seq services) (assoc "services" (sorted-tree (vec services))
                                          "probe-timing" (sorted-tree (select-keys settings probe-timing))))]
      (sha256-hex (json/generate-string profile)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} current-profile?
  "True when a namespace `identity`, as `cluster/namespace-identity` reads
   it, records the hash of the profile its isolation level has under
   `settings`; false for an unlabelled namespace or an unmapped level."
  [settings identity]
  (let [isolation (some->> (:namespace/isolation identity) (keyword "isolation"))
        expected (when isolation (profile-hash settings isolation))]
    (and (some? expected) (= expected (:namespace/profile identity)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (parts (environment-uid "cluster-uid" "namespace-uid"))
  (profile-hash {:kubernetes/image "registry.example.com/w@sha256:..." :kubernetes/keep-alive ["sleep" "infinity"]
                 :kubernetes/runtimes {:isolation/shared-kernel {:runtime/class nil :runtime/node-selector {}}}}
                :isolation/shared-kernel)
  :rcf)
