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
  "What says which code began a run: a hash of the source of every namespace
   that a process has loaded and of every archive on its classpath, and a
   name for each function that the run registers. A later process goes on
   with the run only when both are the same, so that other code does not
   read what the run stored."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.content-hash.interface :as content-hash]
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   [clojure.lang Compiler]
   [java.io File OutputStream]
   [java.security DigestInputStream MessageDigest]
   [java.util HexFormat]
   [java.util.regex Pattern]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private source-extensions
  "The endings that a namespace's source file can have on the classpath."
  [".clj" ".cljc"])

(def ^{:stratum 0} ^:private digest-algorithm
  "The digest that names an archive by its bytes."
  "SHA-256")

(def ^{:stratum 0} ^:private classpath-property
  "The system property that holds the classpath a JVM was started with."
  "java.class.path")

(def ^{:stratum 0} ^:private registries
  "The keys under which a run's context holds the functions that a plan
   names by keyword."
  [:transforms :spawn-fns])

(def ^{:stratum 0} ^:private top-level-class
  "The class name of a function that `defn` made at the top of a namespace:
   the namespace, which is the group, one $, and a name that the compiler
   did not number. Every process gives such a function this name."
  #"([^$]+)\$(?!.*__\d+$)[^$]+")

(defn- ^{:stratum 0} source-hash
  "[name hash] of the source of namespace `n`, a file with one of
   `extensions`, or nil when the classpath has none."
  [extensions n]
  (let [ns-text (str (ns-name n))
        path    (str/replace (namespace-munge ns-text) "." "/")
        source  (some #(io/resource (str path %)) extensions)]
    (when source
      [ns-text (content-hash/content-hash (slurp source))])))

(defn- ^{:stratum 0} archive
  "[name digest] of the classpath entry at `path` when it is a file, as a
   library's jar is: its name, and the `algorithm` digest of its bytes in
   hex. Nil for a directory, whose sources are hashed as they load, and for
   an entry that is not there."
  [algorithm path]
  (let [file   (io/file path)
        digest (MessageDigest/getInstance algorithm)]
    (when (.isFile file)
      (with-open [in (DigestInputStream. (io/input-stream file) digest)]
        (.transferTo in (OutputStream/nullOutputStream)))
      [(.getName file) (.formatHex (HexFormat/of) (.digest digest))])))

(defn- ^{:stratum 0} pin
  "The pin of code whose loaded sources hash to `sources`, with `archives`
   on its classpath: that hash and the hash of the archives. Nil without
   sources."
  [sources archives]
  (when sources
    {:code/sources  sources
     :code/archives (content-hash/content-hash archives)}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} sources-hash
  "The hash of the sources of `namespaces`, by name, or nil when none of
   them has a source with one of `extensions`."
  [extensions namespaces]
  (some-> (into {} (keep (partial source-hash extensions)) namespaces) not-empty content-hash/content-hash))

(defn- ^{:stratum 1} archives
  "[name digest] of each archive on `classpath`, in its order; see
   `archive`."
  [algorithm classpath]
  (let [entries (str/split classpath (re-pattern (Pattern/quote File/pathSeparator)))]
    (into [] (keep (partial archive algorithm)) entries)))

(defn- ^{:stratum 1} function-name
  "[class identity] of `f`, a function or a var that holds one; nil for
   nil. A function that `defn` made at the top of a namespace with a source
   file is known by the hash of that file, as every process knows it. Any
   other, as an anonymous function, one that another function made or one
   typed at a REPL, is known as only this call knows it, so that a run which
   began with one is not resumed."
  [extensions top-level f]
  (when-some [function (if (var? f) (deref f) f)]
    (let [class-name (.getName (class function))
          [_ munged] (re-matches top-level class-name)
          source     (some->> munged Compiler/demunge symbol find-ns (source-hash extensions))]
      [class-name (if source (second source) (str (random-uuid)))])))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} loaded
  "The pin of this process: the hash of the source of every namespace that
   is loaded when the pin is first read and has its source on the classpath,
   and the hash of every archive on the classpath, as a Java library's jar;
   see `pin`. Nil when no namespace has a source."
  (delay
    (let [sources (sources-hash source-extensions (all-ns))
          jars    (archives digest-algorithm (System/getProperty classpath-property))]
      (pin sources jars))))

(defn ^{:stratum 2} registered
  "What names each function that `context` registers for a plan to name by
   keyword, by registry and keyword; see `function-name`. A registry that
   `context` does not have is an empty one."
  [context]
  (let [named (partial function-name source-extensions top-level-class)]
    (into {} (for [registry registries] [registry (update-vals (get context registry) named)]))))

(comment
  @loaded
  (registered {:transforms {:first first}}))
