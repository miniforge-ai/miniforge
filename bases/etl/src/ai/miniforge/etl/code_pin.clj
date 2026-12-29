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
   read what the run stored. `code-origin` says what a process can tell."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.content-hash.interface :as content-hash]
   [ai.miniforge.etl.code-origin :as origin]
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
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

(defn- ^{:stratum 0} source-hash
  "[name identity] of the source of namespace `n`, a file with one of
   `extensions`: the hash of its text. A file written since this process
   started may not hold what was loaded, so its identity is then one of
   this call alone; the text is read first, so that a write after the read
   is seen. Nil when the classpath has no source."
  [extensions n]
  (when-some [[_ url] (origin/source extensions n)]
    (let [hash     (content-hash/content-hash (slurp url))
          written? (origin/written-since? url)]
      [(str (ns-name n)) (if written? (origin/unknown) hash)])))

(defn- ^{:stratum 0} archive
  "[name identity] of the classpath entry at `path` when it is a file, as a
   library's jar is: its name, and the `algorithm` digest of its bytes in
   hex. A file written since this process started, and an archive that is
   not there any more, do not say what the process loaded from them, so
   their identity is one of this call alone. Nil for a directory, whose
   sources are hashed as they load, and for any other entry that is not
   there."
  [algorithm path]
  (let [file   (io/file path)
        there? (.isFile file)
        digest (MessageDigest/getInstance algorithm)]
    (when there?
      (with-open [in (DigestInputStream. (io/input-stream file) digest)]
        (.transferTo in (OutputStream/nullOutputStream))))
    (cond
      (origin/lost-archive? file)               [(.getName file) (origin/unknown)]
      (and there? (origin/written-since? file)) [(.getName file) (origin/unknown)]
      there?                                    [(.getName file) (.formatHex (HexFormat/of) (.digest digest))])))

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
  "[name identity] of each archive on `classpath`, in its order; see
   `archive`."
  [algorithm classpath]
  (let [entries (str/split classpath (re-pattern (Pattern/quote File/pathSeparator)))]
    (into [] (keep (partial archive algorithm)) entries)))

(defn- ^{:stratum 1} function-name
  "[class identity] of `f`, a function or a var that holds one; nil for
   nil. A function whose source file can be told, see `origin/defined-in`,
   is known by that file's identity, as every process that loaded the same
   file knows it. Any other, as an anonymous function, one that another
   function made or one defined at a REPL, is known as only this call knows
   it, so that a run which began with one is not resumed."
  [extensions f]
  (when-some [function (if (var? f) (deref f) f)]
    (let [source (some->> (origin/defined-in extensions function) (source-hash extensions))]
      [(.getName (class function)) (if source (second source) (origin/unknown))])))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} loaded
  "The pin of this process: the hash of the source of every namespace that
   is loaded when the pin is first read and has its source on the classpath,
   and the hash of every archive on the classpath, as a Java library's jar;
   see `pin`. Nil when no namespace has a source. A source or an archive
   written since the process started makes the pin one that no other
   process has."
  (delay
    (let [sources (sources-hash source-extensions (all-ns))
          jars    (archives digest-algorithm (System/getProperty classpath-property))]
      (pin sources jars))))

(defn ^{:stratum 2} registered
  "What names each function that `context` registers for a plan to name by
   keyword, by registry and keyword; see `function-name`. A registry that
   `context` does not have is an empty one."
  [context]
  (let [named (partial function-name source-extensions)]
    (into {} (for [registry registries] [registry (update-vals (get context registry) named)]))))

(comment
  @loaded
  (registered {:transforms {:first first}}))
