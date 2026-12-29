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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.images
  "Loads the default OCI image references from
   `config/dag-executor/runtime/images.edn` and exposes lookups.

   Image references are configuration, not code — adding a new task-runner
   image (or pinning one to a digest) is an EDN edit. Fully-qualified
   references are required by N11-delta §5 so first-run on Podman never
   prompts for short-name resolution."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} images-resource-path
  "Classpath resource path for the image registry EDN."
  "config/dag-executor/runtime/images.edn")

(defn- ^{:stratum 0} read-edn-resource
  [resource-path]
  (when-let [resource (io/resource resource-path)]
    (-> resource slurp edn/read-string)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} images
  "Map of image-key -> {:image :dockerfile :description}, loaded once at
   namespace init."
  (delay (read-edn-resource images-resource-path)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} entry
  "Return the image entry for `image-key`, or nil when not present."
  [image-key]
  (get @images image-key))

(defn ^{:stratum 2} buildable-images
  "Return the map of images the catalog build makes from their bundled
   Dockerfiles, and never pulls: everything except :default and :gateway,
   the entries marked :sidecar? included. :gateway is the model gateway
   sidecar's, which no capsule runs and which the executor builds itself
   (`oci-cli.gateway-image`)."
  []
  (dissoc @images :default :gateway))

(defn ^{:stratum 2} task-runner-images
  "Return the map of images a task can run in: `buildable-images` without
   the entries marked :sidecar? true, which run next to a capsule and
   never hold a task."
  []
  (into {} (remove (fn [[k e]] (or (#{:default :gateway} k) (:sidecar? e)))) @images))

(defn ^{:stratum 2} default-image
  "Fully-qualified default image reference used when an executor config
   omits :image."
  []
  (get-in @images [:default :image]))

(defn ^{:stratum 2} image
  "Fully-qualified image reference for `image-key`, or nil when unknown."
  [image-key]
  (get-in @images [image-key :image]))

(defn ^{:stratum 2} dockerfile
  "Classpath resource path to the Dockerfile for `image-key`, or nil when
   the image has no bundled Dockerfile."
  [image-key]
  (get-in @images [image-key :dockerfile]))
