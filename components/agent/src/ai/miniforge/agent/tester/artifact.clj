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
(ns ai.miniforge.agent.tester.artifact
  "The tester's output: the test artifact schema, its validation and
   enrichment, and summaries of it."
  (:require
   [ai.miniforge.schema.interface :as schema]
   [clojure.string :as str]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} TestFile
  [:map
   [:path [:string {:min 1}]]
   [:content [:string {:min 1}]]])

(def ^{:stratum 0} Coverage
  [:map
   [:lines {:optional true} [:double {:min 0.0 :max 100.0}]]
   [:branches {:optional true} [:double {:min 0.0 :max 100.0}]]
   [:functions {:optional true} [:double {:min 0.0 :max 100.0}]]])

(defn ^{:stratum 0} extract-test-framework
  "Extract the testing framework from file content or context."
  [files context]
  (let [content (str/join "\n" (map :content files))]
    (or (:test-framework context)
        (cond
          (re-find #"\[clojure\.test" content) "clojure.test"
          (re-find #"defspec" content) "test.check"
          (re-find #"midje" content) "midje"
          (re-find #"expectations" content) "expectations"
          (re-find #"@pytest" content) "pytest"
          (re-find #"jest" content) "jest"
          (re-find #"describe\(" content) "mocha"
          :else "clojure.test"))))

(defn ^{:stratum 0} count-assertions
  "Count assertions in test content."
  [content]
  (+ (count (re-seq #"\(is\s" content))
     (count (re-seq #"\(are\s" content))
     (count (re-seq #"\(testing\s" content))
     (count (re-seq #"assert" content))
     (count (re-seq #"expect\(" content))))

(defn ^{:stratum 0} count-test-cases
  "Count test cases in test content."
  [content]
  (+ (count (re-seq #"\(deftest\s" content))
     (count (re-seq #"\(defspec\s" content))
     (count (re-seq #"def test_" content))
     (count (re-seq #"it\(" content))
     (count (re-seq #"test\(" content))))

(defn ^{:stratum 0} test-artifact-metrics
  "Build the success metrics payload for a test artifact from the
   `normalized` LLM result. A call that reported no usage marks `:tokens`
   a lower bound."
  [tests {:keys [tokens cost-usd usage-unavailable?]}]
  (cond-> {:test-files (count (:test/files tests))
           :test-type (:test/type tests)
           :assertions (:test/assertions-count tests)
           :cases (:test/cases-count tests)
           :tokens tokens
           :cost-usd cost-usd}
    usage-unavailable? (assoc :usage-unavailable? true)))

(defn ^{:stratum 0} test-summary
  [artifact]
  {:id (:test/id artifact)
   :file-count (count (:test/files artifact))
   :type (:test/type artifact)
   :framework (:test/framework artifact)
   :assertions (:test/assertions-count artifact)
   :cases (:test/cases-count artifact)
   :coverage (:test/coverage artifact)})

(defn ^{:stratum 0} coverage-meets-threshold?
  [artifact & {:keys [lines branches functions]
               :or {lines 80.0 branches 70.0 functions 80.0}}]
  (let [coverage (:test/coverage artifact {})]
    (and (>= (get coverage :lines 0) lines)
         (>= (get coverage :branches 0) branches)
         (>= (get coverage :functions 0) functions))))

(defn ^{:stratum 0} tests-by-path
  [artifact]
  (into {} (map (juxt :path :content) (:test/files artifact))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} TestArtifact
  [:map
   [:test/id uuid?]
   [:test/files [:vector TestFile]]
   [:test/type [:enum :unit :integration :property :e2e :acceptance]]
   [:test/coverage {:optional true} Coverage]
   [:test/framework {:optional true} [:string {:min 1}]]
   [:test/assertions-count {:optional true} [:int {:min 0}]]
   [:test/cases-count {:optional true} [:int {:min 0}]]
   [:test/summary {:optional true} [:string {:min 1}]]
   [:test/created-at {:optional true} inst?]])

(defn- ^{:stratum 1} count-test-file-assertions
  "Count assertions across all files in a test artifact."
  [test-files]
  (->> test-files
       (map :content)
       (map count-assertions)
       (reduce + 0)))

(defn- ^{:stratum 1} count-test-file-cases
  "Count cases across all files in a test artifact."
  [test-files]
  (->> test-files
       (map :content)
       (map count-test-cases)
       (reduce + 0)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} validate-test-artifact
  [artifact]
  (let [schema-valid? (m/validate TestArtifact artifact)]
    (if-not schema-valid?
      {:valid? false
       :errors (schema/explain TestArtifact artifact)}
      ;; Additional validations
      (let [files (:test/files artifact)
            non-test-paths (filter #(not (re-find #"_test\.clj|_test\.cljc|\.test\.|test_|_spec\." (:path %)))
                                   files)
            missing-assertions? (and (:test/assertions-count artifact)
                                     (<= (:test/assertions-count artifact) 0))]
        (cond
          (seq non-test-paths)
          {:valid? false
           :errors {:files (str "Files don't follow test naming convention: "
                                (mapv :path non-test-paths))}}

          missing-assertions?
          {:valid? false
           :errors {:assertions "Test artifact has no assertions"}}

          :else
          {:valid? true :errors nil})))))

(defn ^{:stratum 2} enrich-test-artifact
  "Attach normalized metadata to a parsed test artifact."
  [tests context]
  (let [test-files (:test/files tests)]
    (-> tests
        (update :test/id #(or % (random-uuid)))
        (assoc :test/framework (extract-test-framework test-files context))
        (assoc :test/assertions-count
               (if (contains? tests :test/assertions-count)
                 (:test/assertions-count tests)
                 (count-test-file-assertions test-files)))
        (assoc :test/cases-count
               (if (contains? tests :test/cases-count)
                 (:test/cases-count tests)
                 (count-test-file-cases test-files)))
        (assoc :test/created-at (or (:test/created-at tests)
                                    (java.util.Date.))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Validate a test artifact
  (validate-test-artifact
   {:test/id (random-uuid)
    :test/files [{:path "test/example_test.clj"
                  :content "(ns example-test (:require [clojure.test :refer :all]))"}]
    :test/type :unit})
  ;; => {:valid? true, :errors nil}

  ;; Check coverage threshold
  (coverage-meets-threshold?
   {:test/coverage {:lines 85.0 :branches 75.0 :functions 90.0}}
   :lines 80.0 :branches 70.0)
  ;; => true

  :leave-this-here)
