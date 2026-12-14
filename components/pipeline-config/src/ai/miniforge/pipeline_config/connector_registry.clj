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
(ns ai.miniforge.pipeline-config.connector-registry
  "Atom-backed registry mapping connector type keywords to factory functions."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.pipeline-config.messages :as msg])
  (:import [java.nio.charset StandardCharsets]
           [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} ref-uuid [ref-name]
  (UUID/nameUUIDFromBytes (.getBytes (pr-str ref-name) StandardCharsets/UTF_8)))

(defn ^{:stratum 0} create-connector-registry
  "Create an empty connector registry."
  []
  (atom {}))

(defn ^{:stratum 0} register-connector!
  "Register a connector type with its factory function and metadata.
   factory-fn: zero-arg function returning a connector instance.
   metadata: connector metadata map (name, capabilities, etc.)."
  [registry type-kw factory-fn metadata]
  (swap! registry assoc type-kw {:factory-fn factory-fn :metadata metadata})
  nil)

(defn- ^{:stratum 0} entry->metadata
  "Extract [type-kw metadata] from a registry entry."
  [[k v]]
  [k (:metadata v)])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} instantiate-connectors
  "Given a registry and a map of {symbolic-ref → connector-type-keyword},
   create connector instances. Each gets the UUID that stands for its
   symbolic ref in every process, so a ref written down in one, such as a
   spawned stage's, names the same connector in the next.
   Returns {:connector-refs {symbolic-ref → uuid} :connectors {uuid → instance}}
   or an anomaly map with `:anomaly/type :not-found` when a connector type is
   not registered."
  [registry connector-refs]
  (let [reg @registry]
    (reduce-kv
     (fn [acc ref-name type-kw]
       (if-let [entry (get reg type-kw)]
         (let [uuid (ref-uuid ref-name)
               instance ((:factory-fn entry))]
           (-> acc
               (assoc-in [:connector-refs ref-name] uuid)
               (assoc-in [:connectors uuid] instance)))
         (reduced
          (anomaly/anomaly :not-found
                           (msg/t :registry/connector-not-found {:type type-kw})
                           {:type type-kw :ref ref-name}))))
     {:connector-refs {} :connectors {}}
     connector-refs)))

(defn ^{:stratum 1} list-connectors
  "Return all registered connector types with metadata."
  [registry]
  (into {} (map entry->metadata) @registry))
