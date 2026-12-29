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
(ns ai.miniforge.etl.code-pin
  "The pin that says which code began a run: a hash of the source of every
   namespace that a process has loaded. A later process goes on with the run
   only when its pin is the same, so that other code does not read what the
   run stored."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.content-hash.interface :as content-hash]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private source-extensions
  "The endings that a namespace's source file can have on the classpath."
  [".clj" ".cljc"])

(defn- ^{:stratum 0} source-hash
  "[name hash] of the source of namespace `n`, a file with one of
   `extensions`, or nil when the classpath has none."
  [extensions n]
  (let [ns-text (str (ns-name n))
        path    (str/replace (namespace-munge ns-text) "." "/")
        source  (some #(io/resource (str path %)) extensions)]
    (when source
      [ns-text (content-hash/content-hash (slurp source))])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} sources-hash
  "The hash of the sources of `namespaces`, by name, or nil when none of
   them has a source with one of `extensions`."
  [extensions namespaces]
  (some-> (into {} (keep (partial source-hash extensions)) namespaces) not-empty content-hash/content-hash))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} loaded
  "The pin of this process: the hash of the source of every namespace that
   is loaded when the pin is first read and has its source on the classpath,
   libraries and the caller's own transforms included. Nil when no namespace
   has."
  (delay (sources-hash source-extensions (all-ns))))

(comment
  @loaded)
