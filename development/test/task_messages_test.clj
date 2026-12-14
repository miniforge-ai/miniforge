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
(ns task-messages-test
  "The bb-task catalog and the task sources on disk agree: every key a task
   passes to `msg/t` has an entry, every entry has a caller, and a migrated
   task prints no prose literal. A missing key renders its bare name instead
   of failing, so only this test notices."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.set :as set]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [task-messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private migrated-tasks
  "Task files that route all their prose through the catalog. A migration
   adds its file here, and the test then holds it to that."
  #{"release_notes.clj" "storage_guard_check.clj" "stratum.clj"})

(defn- ^{:stratum 0} catalog
  []
  (-> msg/catalog-resource io/resource slurp edn/read-string (get msg/catalog-section)))

(defn- ^{:stratum 0} task-sources
  ;; Relative to the repo root, which `bb test:dev` runs from.
  []
  (let [tasks-dir "tasks"]
    (->> (.listFiles (io/file tasks-dir))
         (filter #(str/ends-with? (.getName ^java.io.File %) ".clj"))
         (sort-by #(.getName ^java.io.File %)))))

(defn- ^{:stratum 0} read-forms
  [^java.io.File f]
  (with-open [r (java.io.PushbackReader. (io/reader f))]
    (binding [*read-eval* false]
      (into [] (take-while #(not= ::eof %))
            (repeatedly #(read {:eof ::eof} r))))))

(defn- ^{:stratum 0} calls-to
  [heads form]
  (filter #(and (seq? %) (contains? heads (first %)))
          (tree-seq coll? seq form)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} called-keys
  ;; Keys chosen inline, as in (msg/t (if warn? :a/x :a/y)), count too.
  []
  (let [translator 'msg/t]
    (for [f (task-sources)
          form (read-forms f)
          call (calls-to #{translator} form)
          k (filter qualified-keyword? (tree-seq coll? seq (second call)))]
      {:file (.getName ^java.io.File f) :key k})))

(defn- ^{:stratum 1} printed-literals
  ;; Any string literal in a print call's arguments bypassed the catalog.
  [^java.io.File f]
  (let [print-fns #{'println 'print 'printf}]
    (for [form (read-forms f)
          call (calls-to print-fns form)
          s (filter string? (tree-seq coll? seq (rest call)))]
      s)))

(deftest ^{:stratum 1} test-translator-reads-the-catalog
  (testing "given a key with no params → t returns the catalog entry"
    (is (= (get (catalog) :stratum/findings-remain)
           (msg/t :stratum/findings-remain)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-every-called-key-has-a-catalog-entry
  (let [entries (catalog)
        calls   (called-keys)
        files   (set (map :file calls))]
    (testing "given the task sources → the scan finds a call in every migrated task"
      (is (set/subset? migrated-tasks files)))
    (testing "given a key chosen inline in a call → the scan collects it"
      (is (some #(= :severity/warning (:key %)) calls)))
    (testing "given a called key → the catalog has a string for it"
      (doseq [{:keys [file key]} calls]
        (is (string? (get entries key))
            (str file " calls msg/t with " key ", which the catalog lacks"))))))

(deftest ^{:stratum 2} test-every-catalog-entry-has-a-caller
  (testing "given the catalog → no entry is left without a task calling it"
    (is (empty? (set/difference (set (keys (catalog)))
                                (set (map :key (called-keys))))))))

(deftest ^{:stratum 2} test-migrated-tasks-print-no-prose-literal
  (doseq [f (task-sources)
          :when (contains? migrated-tasks (.getName ^java.io.File f))]
    (testing (str "given " (.getName ^java.io.File f) " → its print calls hold no string literal")
      (is (empty? (printed-literals f))))))
