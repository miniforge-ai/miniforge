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
(ns ai.miniforge.etl.code-origin
  "Where the code of a process came from, as far as the process can tell:
   which file holds a namespace's source, whether a file was written since
   the process started, whether an archive of the classpath is gone, and
   which namespace's file defined a function. What it cannot tell gets an
   identity that nothing else has."
  {:miniforge/runtime :jvm-only}
  (:require
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   [clojure.lang Compiler]
   [java.io File]
   [java.lang.management ManagementFactory]
   [java.net URL]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private file-protocol
  "The protocol of a URL that names a file of its own, not an entry of an
   archive."
  "file")

(def ^{:stratum 0} ^:private write-grain-ms
  "The coarsest grain in which a file system that this runs on keeps the
   time a file was written: one second, in milliseconds."
  1000)

(def ^{:stratum 0} ^:private unreadable-write-time
  "What the JVM gives as the write time of a file that is not there, or
   that it cannot read."
  0)

(def ^{:stratum 0} ^:private archive-ending
  "The ending, in lower case, of a file that the JVM takes for an archive
   of classes when it expands a classpath wildcard."
  ".jar")

(def ^{:stratum 0} ^:private top-level-class
  "The class name of a function: the munged namespace up to the first $,
   and the rest, which are the groups. The rest is the munged name of the
   var that holds a function compiled at the top of a namespace."
  #"([^$]+)\$(.+)")

(defn ^{:stratum 0} unknown
  "An identity for code whose origin cannot be told. No other call gives
   it, so a run that is pinned to it is never resumed."
  []
  (str (random-uuid)))

(defn ^{:stratum 0} source
  "[path url] of the source of namespace `n`: its file with one of
   `extensions` on the classpath, under the path that the namespace is
   loaded from. Nil when the classpath has none."
  [extensions n]
  (let [base  (str/replace (namespace-munge (str (ns-name n))) "." "/")
        paths (map (partial str base) extensions)]
    (some #(when-some [url (io/resource %)] [% url]) paths)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} started
  "When this process started, in milliseconds, taken back to the grain of
   a file's write time: a file written in the second that the process
   started in counts as written since."
  []
  (let [at (.getStartTime (ManagementFactory/getRuntimeMXBean))]
    (- at (mod at write-grain-ms))))

(defn ^{:stratum 1} lost-archive?
  "True when `file`, an entry of the classpath, is named as an archive and
   is not there: the process may have loaded classes from it before it
   went, and a later process would load them from elsewhere."
  [^File file]
  (and (not (.exists file)) (str/ends-with? (str/lower-case (.getName file)) archive-ending)))

(defn ^{:stratum 1} defined-in
  "The namespace whose source file defined `function`, or nil when that
   cannot be told. It can be told of a function compiled at the top of a
   namespace, when the var of its name holds this very function and was
   defined from the namespace's own file with one of `extensions`. An
   anonymous function has no such var, and one defined again at a REPL has
   a var that names no such file."
  [extensions function]
  (let [[_ ns-part name-part] (re-matches top-level-class (.getName (class function)))
        found  (some-> ns-part Compiler/demunge symbol find-ns)
        holder (when found (get (ns-interns found) (symbol (Compiler/demunge name-part))))
        [path] (when found (source extensions found))]
    (when (and holder path (identical? function @holder) (= path (:file (meta holder))))
      found)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} written-since?
  "True when `file`, a file or the URL of one, was written at or after
   `since`, in milliseconds, which is the start of this process when not
   given: the process may have loaded something else from the file than it
   holds now. So may it have when the write time cannot be read, as of a
   file that is not there any more. False for a URL into an archive, which
   is itself a file of the classpath."
  ([file]
   (written-since? (started) file))
  ([since file]
   (let [in-archive? (and (instance? URL file) (not= file-protocol (.getProtocol ^URL file)))
         written     (when-not in-archive? (.lastModified (io/file file)))]
     (and (some? written) (or (= unreadable-write-time written) (<= since written))))))

(comment
  (source [".clj" ".cljc"] (the-ns 'clojure.string))
  (written-since? (io/file "deps.edn"))
  (lost-archive? (io/file "gone.jar"))
  (defined-in [".clj" ".cljc"] str/join))
