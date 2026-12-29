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
(ns oss-experiment
  "Run the candidate's frozen regression cases without model or GitHub credentials."
  (:require [babashka.cli :as cli]
            [cheshire.core :as json]
            [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [ai.miniforge.bb-test-runner.interface :as test-runner])
  (:import [java.security MessageDigest]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} execute! [directory & argv]
  (str/trim (:out (apply process/shell {:dir directory :out :string :err :string} argv))))

(defn ^{:stratum 0} write-json! [path value]
  (fs/create-dirs (fs/parent path))
  (spit path (str (json/generate-string value {:pretty true}) "\n")))

(defn ^{:stratum 0} digest [text]
  (let [bytes (.digest (MessageDigest/getInstance "SHA-256") (.getBytes text "UTF-8"))]
    (apply str (map #(format "%02x" (bit-and 255 %)) bytes))))

(defn ^{:stratum 0} namespace-for [path]
  (test-runner/path->ns-symbol (str/replace (second (str/split path #"/test/" 2)) #"\.cljc$" ".clj")))

(defn ^{:stratum 0} test-input-root [path]
  (second (re-find #"^((?:components|bases)/[^/]+/(?:test|test-resources))/" path)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} frozen-tests! [checkout baseline head]
  (let [diff (execute! checkout "git" "diff" "--no-renames" "--name-status" baseline head "--" "components/" "bases/")
        changes (map #(str/split % #"\t" 2) (str/split-lines diff))
        inputs (filter #(test-input-root (second %)) changes)
        tests (mapv second (filter #(and (not= "D" (first %))
                                         (re-matches #"(components|bases)/[^/]+/test/.+_test\.cljc?" (second %))) inputs))
        roots (vec (sort (set (map #(test-input-root (second %)) inputs))))
        tree (if (seq roots) (apply execute! checkout "git" "ls-tree" "-r" head "--" roots) "")
        linked? (boolean (re-find #"(?m)^(120000|160000)\s" tree))]
    (when (and (seq roots) (not linked?) (not= head (execute! checkout "git" "rev-parse" "HEAD")))
      (apply execute! checkout "git" "restore" "--source" head "--staged" "--worktree" "--" roots))
    {:tests tests :roots roots :tree tree :linked? linked?}))

(defn ^{:stratum 1} run-tests! [source checkout cases]
  (let [manifest (str (fs/create-temp-file {:prefix "catalog-cases-" :suffix ".edn"}))
        counts-path (str (fs/create-temp-file {:prefix "catalog-counts-" :suffix ".edn"}))
        runner (str (fs/path source "tasks/catalog_test_runner.clj"))
        namespaces (mapv namespace-for (:tests cases))]
    (spit manifest (pr-str {:namespaces namespaces :paths (mapv #(str (fs/path checkout %)) (:tests cases))}))
    (let [result (process/sh {:dir checkout} "clojure" "-M:test:dev" "-i" runner "-e"
                             "(apply catalog-test-runner/-main *command-line-args*)" "--" manifest counts-path)
          counts (when (seq (slurp counts-path)) (edn/read-string (slurp counts-path)))]
      (println (:out result))
      (binding [*out* *err*] (println (:err result)))
      {:exit (:exit result) :counts counts})))

(defn ^{:stratum 1} receipt [opts cases result]
  (let [identity (select-keys opts [:variant :baseline_commit :head_commit :attempt_id])
        test-digest (digest (pr-str cases))]
    (merge identity result {:schema_version 1 :test_digest test-digest :test_paths (:tests cases) :input_roots (:roots cases)})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-experiment! [args]
  (let [opts (cli/parse-opts args)
        cases (frozen-tests! (:checkout opts) (:baseline_commit opts) (:head_commit opts))
        result (if (:linked? cases) {:exit 1 :counts {:test 0 :error 1 :fail 0}}
                   (run-tests! (:source opts) (:checkout opts) cases))
        observed (execute! (:checkout opts) "git" "rev-parse" "HEAD")
        proof (assoc (receipt opts cases result) :observed_commit observed)]
    (write-json! (:output opts) proof)))
