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
(ns ai.miniforge.model-gateway.interface-test
  (:require
   [ai.miniforge.model-gateway.interface :as gateway]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]])
  (:import
   (java.io PushbackReader)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} ns-form
  "The first form of classpath file `path`."
  [path]
  (with-open [r (PushbackReader. (io/reader (io/resource path)))]
    (read r)))

(defn- ^{:stratum 0} required
  "The namespaces an `ns` form requires."
  [form]
  (->> form
       (filter #(and (seq? %) (= :require (first %))))
       (mapcat rest)
       (map #(if (sequential? %) (first %) %))))

(defn- ^{:stratum 0} file-of
  "The classpath path of namespace `sym`."
  [sym]
  (str (-> (name sym) (str/replace "-" "_") (str/replace "." "/")) ".clj"))

(deftest ^{:stratum 0} test-program-files-are-on-the-classpath
  (doseq [path gateway/program-files]
    (is (io/resource path) path)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-program-files-require-only-each-other-and-babashka
  (let [listed (set gateway/program-files)]
    (doseq [path gateway/program-files
            :when (str/ends-with? path ".clj")
            sym  (required (ns-form path))]
      (is (or (str/starts-with? (name sym) "clojure.")
              (str/starts-with? (name sym) "org.httpkit.")
              (str/starts-with? (name sym) "cheshire.")
              (contains? listed (file-of sym)))
          (str path " requires " sym)))))
