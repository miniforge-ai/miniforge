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
(ns ai.miniforge.agent.tester.response
  "Reading the tester's LLM response: an EDN test artifact, or test files
   from its markdown code blocks."
  (:require
   [clojure.edn :as edn]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} try-parse-edn-block
  "Try to extract a test artifact EDN map from a fenced code block."
  [text]
  (when-let [match (re-find #"```(?:clojure|edn)?\s*\n(\{[\s\S]*?\})\n```" text)]
    (try
      (let [parsed (edn/read-string (second match))]
        (when (and (map? parsed) (or (:test/id parsed) (:test/files parsed)))
          parsed))
      (catch Exception _ nil))))

(defn- ^{:stratum 0} try-parse-raw-edn
  "Try to parse the entire text as an EDN test artifact."
  [text]
  (try
    (let [parsed (edn/read-string text)]
      (when (and (map? parsed) (or (:test/id parsed) (:test/files parsed)))
        parsed))
    (catch Exception _ nil)))

(defn- ^{:stratum 0} infer-test-path
  "Infer a test file path from code content."
  [content idx]
  (let [ns-match (re-find #"\(ns\s+([^\s\)]+)" content)
        ns-name (or (second ns-match) (str "generated-test-" idx))]
    (str "test/" (str/replace ns-name "." "/")
         (when-not (str/ends-with? ns-name "-test") "_test")
         ".clj")))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} parse-test-response
  "Parse the LLM response to extract test artifact.
   Tries EDN code blocks first, then raw EDN."
  [response-content]
  (or (try-parse-edn-block response-content)
      (try-parse-raw-edn response-content)))

(defn ^{:stratum 1} extract-test-code-blocks
  "Extract test code blocks from markdown response.
   Matches any Clojure code block containing test-like content."
  [response-content]
  (let [blocks (re-seq #"```(?:clojure|clj)?\s*\n([\s\S]*?)```" response-content)]
    (when (seq blocks)
      (let [test-blocks (->> blocks
                             (map second)
                             (filter #(or (re-find #"deftest\s" %)
                                          (re-find #"\(ns\s" %)
                                          (re-find #"clojure\.test" %)
                                          (re-find #"\(is\s" %))))]
        (when (seq test-blocks)
          (->> test-blocks
               (map-indexed (fn [idx content]
                              {:path (infer-test-path content idx)
                               :content (str/trim content)}))
               vec))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} code-block-test-artifact
  "Derive a test artifact from markdown code blocks when structured EDN is absent."
  [content]
  (when-let [files (extract-test-code-blocks content)]
    {:test/id (random-uuid)
     :test/files files
     :test/type :unit
     :test/summary "Tests from code blocks"
     :test/created-at (java.util.Date.)}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (parse-test-response "{:test/files [{:path \"test/a_test.clj\" :content \"(ns a-test)\"}]}")

  :leave-this-here)
