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
(ns ai.miniforge.phase.loader
  "Generic resource-driven loader for phase implementation namespaces."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:dynamic phase-loader-config-resource
  "Classpath resource path for phase implementation namespace declarations."
  "config/phase/namespaces.edn")

(defonce ^{:stratum 0} loaded-phase-namespaces (atom nil))

(defn- ^{:stratum 0} normalize-phase-namespace
  "Normalize configured phase namespace entries to symbols."
  [entry]
  (cond
    (symbol? entry) entry
    (string? entry) (symbol entry)
    :else nil))

(defn- ^{:stratum 0} read-phase-loader-config
  "Read a single phase loader config resource."
  [resource]
  (let [config (-> resource slurp edn/read-string)]
    (get config :phase/namespaces [])))

(def ^:private ^{:stratum 0} namespace-file-suffixes
  "The files `require` loads a namespace from, by suffix on its resource path."
  [".clj" ".cljc" "__init.class"])

(defn ^{:stratum 0} require-ns!
  [ns-sym]
  (require ns-sym))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} ns-on-classpath?
  [ns-sym]
  (let [path (.replace (namespace-munge ns-sym) "." "/")]
    (boolean (some #(io/resource (str path %)) namespace-file-suffixes))))

(defn ^{:stratum 1} configured-phase-namespaces
  "Phase implementation namespaces declared by all matching classpath
   resources, each once."
  []
  (->> (enumeration-seq (.getResources (clojure.lang.RT/baseLoader)
                                       phase-loader-config-resource))
       (mapcat read-phase-loader-config)
       (map normalize-phase-namespace)
       (filter some?)
       distinct
       vec))

(defn ^{:stratum 1} reset-loader!
  "Reset loader state for tests."
  []
  (reset! loaded-phase-namespaces nil))

(defn ^{:stratum 1} skipped-phase-namespaces
  "Configured phase namespaces the last load skipped because they are not on
   the classpath. Nil before the first load."
  []
  (:skipped @loaded-phase-namespaces))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} ensure-phase-implementations-loaded!
  "Require the configured phase implementation namespaces that are on the
   classpath, once per process.

   This is an intentional runtime loader boundary: phase implementations are
   selected by classpath EDN resources so products can compose different phase
   sets without hard-coding every implementation namespace here.

   A namespace with no source or compiled class on the classpath is skipped,
   not required. A present namespace that fails to load throws, and the next
   call tries the load again.

   The first caller loads and any other waits for it. A plan file's tasks
   start in parallel with nothing loaded yet, and on the JVM two threads
   requiring the same namespace at once see it half loaded.

   Returns {:loaded [ns ...] :skipped [ns ...]}."
  []
  (or @loaded-phase-namespaces
      (locking loaded-phase-namespaces
        (or @loaded-phase-namespaces
            (let [all-namespaces (configured-phase-namespaces)
                  grouped        (group-by ns-on-classpath? all-namespaces)
                  present        (vec (get grouped true []))
                  skipped        (vec (get grouped false []))]
              (doseq [ns-sym present]
                (require-ns! ns-sym))
              (reset! loaded-phase-namespaces {:loaded present :skipped skipped}))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (configured-phase-namespaces)
  (ensure-phase-implementations-loaded!)
  (reset-loader!)
  :leave-this-here)
