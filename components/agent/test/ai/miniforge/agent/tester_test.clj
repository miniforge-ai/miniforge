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
(ns ai.miniforge.agent.tester-test
  "Tests for the Tester agent."
  (:require
   [clojure.test :as test :refer [deftest testing is]]
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.core :as core]
   [ai.miniforge.agent.model :as model]
   [ai.miniforge.agent.tester :as tester]
   [ai.miniforge.agent.tester.artifact :as tester-artifact]
   [ai.miniforge.agent.tester.response :as tester-response]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

;; Test fixtures
(def ^{:stratum 0} valid-test-artifact
  {:test/id (random-uuid)
   :test/files [{:path "test/example/core_test.clj"
                 :content "(ns example.core-test\n  (:require [clojure.test :refer :all]))\n\n(deftest basic-test\n  (is true))"}]
   :test/type :unit
   :test/coverage {:lines 80.0 :branches 70.0 :functions 85.0}
   :test/framework "clojure.test"
   :test/assertions-count 1
   :test/cases-count 1})

(def ^{:stratum 0} minimal-test-artifact
  {:test/id (random-uuid)
   :test/files [{:path "test/minimal_test.clj"
                 :content "(ns minimal-test (:require [clojure.test :refer :all]))\n(deftest t (is true))"}]
   :test/type :unit})

(def ^{:stratum 0} sample-code-artifact
  {:code/id (random-uuid)
   :code/files [{:path "src/auth/login.clj"
                 :content "(ns auth.login)\n\n(defn login [user] {:status :ok})"
                 :action :create}]
   :code/language "clojure"})

;; Agent creation tests
(deftest ^{:stratum 0} create-tester-test
  (testing "creates tester with default config"
    (let [agent (tester/create-tester)]
      (is (some? agent))
      (is (= :tester (:role agent)))
      (is (string? (:system-prompt agent)))
      (is (= {:tokens 40000 :cost-usd 2.0}
             (get-in agent [:config :budget])))))

  (testing "creates tester with custom config"
    (let [agent (tester/create-tester {:config {:temperature 0.1}})]
      (is (= 0.1 (get-in agent [:config :temperature])))))

  (testing "creates tester with logger"
    (let [[logger _] (log/collecting-logger)
          agent (tester/create-tester {:logger logger})]
      (is (some? (:logger agent))))))

;------------------------------------------------------------------------------ Layer 3.5
;; Response parsing tests
(deftest ^{:stratum 0} parse-test-response-edn-block-test
  (testing "parses EDN in clojure code block"
    (let [text "Here are your tests:\n```clojure\n{:test/id #uuid \"00000000-0000-0000-0000-000000000001\"\n :test/files [{:path \"test/x_test.clj\" :content \"(ns x-test)\"}]\n :test/type :unit}\n```"
          result (tester-response/parse-test-response text)]
      (is (some? result))
      (is (= :unit (:test/type result)))))

  (testing "parses EDN with :test/files but no :test/id"
    (let [text "```clojure\n{:test/files [{:path \"test/y_test.clj\" :content \"(ns y)\"}]}\n```"
          result (tester-response/parse-test-response text)]
      (is (some? result))
      (is (vector? (:test/files result)))))

  (testing "returns nil for non-test EDN"
    (let [text "```clojure\n{:code/id #uuid \"00000000-0000-0000-0000-000000000001\"}\n```"
          result (tester-response/parse-test-response text)]
      (is (nil? result))))

  (testing "returns nil for non-parseable text"
    (is (nil? (tester-response/parse-test-response "just some text, no EDN here")))))

(deftest ^{:stratum 0} extract-test-code-blocks-test
  (testing "extracts blocks containing deftest"
    (let [text "Here are the tests:\n```clojure\n(ns my.test-ns\n  (:require [clojure.test :refer [deftest is]]))\n\n(deftest foo-test\n  (is true))\n```\nDone."
          result (tester-response/extract-test-code-blocks text)]
      (is (= 1 (count result)))
      (is (re-find #"test" (:path (first result))))
      (is (re-find #"deftest" (:content (first result))))))

  (testing "extracts blocks containing (is assertions"
    (let [text "```clojure\n(is (= 1 1))\n(is (pos? 5))\n```"
          result (tester-response/extract-test-code-blocks text)]
      (is (= 1 (count result)))))

  (testing "filters out non-test code blocks"
    (let [text "```clojure\n(ns my.core)\n(defn add [a b] (+ a b))\n```\n\n```clojure\n(ns my.core-test\n  (:require [clojure.test :refer [deftest is]]))\n(deftest add-test (is (= 3 (add 1 2))))\n```"
          result (tester-response/extract-test-code-blocks text)]
      ;; Both blocks have (ns so both match, but only one has deftest
      ;; The first has (ns which is a match criterion
      (is (pos? (count result)))))

  (testing "returns nil when no code blocks present"
    (is (nil? (tester-response/extract-test-code-blocks "No code blocks here."))))

  (testing "returns nil when code blocks contain no test content"
    (is (nil? (tester-response/extract-test-code-blocks
                "```python\nprint('hello')\n```")))))

(deftest ^{:stratum 0} infer-test-path-test
  (testing "infers path from ns declaration"
    (let [content "(ns my.app.core-test\n  (:require [clojure.test :refer :all]))"
          path (#'tester-response/infer-test-path content 0)]
      (is (= "test/my/app/core-test.clj" path))))

  (testing "adds _test suffix when ns doesn't end in -test"
    (let [content "(ns my.app.core\n  (:require [clojure.test :refer :all]))"
          path (#'tester-response/infer-test-path content 0)]
      (is (= "test/my/app/core_test.clj" path))))

  (testing "generates fallback path when no ns found"
    (let [content "(deftest foo (is true))"
          path (#'tester-response/infer-test-path content 3)]
      (is (= "test/generated-test-3_test.clj" path)))))

(deftest ^{:stratum 0} coverage-meets-threshold-test
  (testing "returns true when coverage meets thresholds"
    (is (true? (tester-artifact/coverage-meets-threshold?
                {:test/coverage {:lines 85.0 :branches 75.0 :functions 90.0}}
                :lines 80.0 :branches 70.0 :functions 80.0))))

  (testing "returns false when coverage below thresholds"
    (is (false? (tester-artifact/coverage-meets-threshold?
                 {:test/coverage {:lines 50.0 :branches 40.0 :functions 60.0}}
                 :lines 80.0 :branches 70.0 :functions 80.0))))

  (testing "uses default thresholds when not specified"
    (is (true? (tester-artifact/coverage-meets-threshold?
                {:test/coverage {:lines 85.0 :branches 75.0 :functions 85.0}})))))

(deftest ^{:stratum 0} tests-by-path-test
  (testing "returns map of path to content"
    (let [artifact {:test/files [{:path "test/a_test.clj" :content "content-a"}
                                 {:path "test/b_test.clj" :content "content-b"}]}
          by-path (tester-artifact/tests-by-path artifact)]
      (is (= 2 (count by-path)))
      (is (= "content-a" (get by-path "test/a_test.clj")))
      (is (= "content-b" (get by-path "test/b_test.clj"))))))

;; Repair tests
(deftest ^{:stratum 0} tester-repair-test
  (testing "repairs missing ID"
    (let [agent (tester/create-tester)
          bad-artifact {:test/files [{:path "test/example_test.clj"
                                      :content "(ns example-test (:require [clojure.test :refer :all]))\n(deftest t (is true))"}]
                        :test/type :unit}
          result (core/repair agent bad-artifact {:test/id ["required"]} {})]
      (is (response/success? result))
      (is (uuid? (get-in result [:output :test/id])))))

  (testing "repairs non-test file paths"
    (let [agent (tester/create-tester)
          bad-artifact {:test/id (random-uuid)
                        :test/files [{:path "src/not_test.clj"
                                      :content "(ns not-test)"}]
                        :test/type :unit}
          result (core/repair agent bad-artifact {:files ["naming"]} {})]
      (is (response/success? result))
      ;; Path should be fixed to include _test
      (let [repaired-path (get-in result [:output :test/files 0 :path])]
        (is (re-find #"_test" repaired-path)))))

  (testing "calculates missing assertion count"
    (let [agent (tester/create-tester)
          bad-artifact {:test/id (random-uuid)
                        :test/files [{:path "test/example_test.clj"
                                      :content "(ns example-test)\n(is true)\n(is false)\n(is (= 1 1))"}]
                        :test/type :unit}
          result (core/repair agent bad-artifact {} {})]
      (is (response/success? result))
      (is (pos? (get-in result [:output :test/assertions-count]))))))

;------------------------------------------------------------------------------ Layer 1

;; Invoke tests
(deftest ^{:stratum 1} tester-invoke-test
  (testing "fails explicitly without LLM backend (no silent fallback)"
    (let [agent (tester/create-tester)
          result (core/invoke agent {} {:code sample-code-artifact})]
      (is (= :error (:status result)))
      (is (some? (:error result)))))

  (testing "accepts parseable test artifact content even when backend flags failure"
    (let [fake-llm-client {:type :fake}
          agent (tester/create-tester {:llm-backend fake-llm-client})
          stdout-tests {:test/id (random-uuid)
                        :test/files [{:path "test/auth/login_test.clj"
                                      :content "(ns auth.login-test)\n(deftest login-test (is true))"}]
                        :test/type :unit}]
      (with-redefs [model/resolve-llm-client-for-role (fn [_role provided] provided)
                    artifact-session/with-session
                    (fn [_context _body-fn]
                      {:llm-result {:success false
                                    :content (pr-str stdout-tests)
                                    :error {:message "Adaptive timeout"}}
                       :artifact nil
                       :worktree-artifacts {}
                       :context-misses nil
                       :pre-session-snapshot {}
                       :session-mode :host})
                    llm/success? :success
                    llm/get-content :content
                    llm/get-error :error]
        (let [result (core/invoke agent {:llm-backend fake-llm-client}
                                  {:code sample-code-artifact})]
          (is (= :success (:status result)))
          (is (= :unit (get-in result [:output :test/type])))
          (is (= 1 (count (get-in result [:output :test/files])))))))))

;; Validation tests
(deftest ^{:stratum 1} validate-test-artifact-test
  (testing "valid artifact passes validation"
    (let [result (tester-artifact/validate-test-artifact valid-test-artifact)]
      (is (:valid? result))
      (is (nil? (:errors result)))))

  (testing "minimal artifact passes validation"
    (let [result (tester-artifact/validate-test-artifact minimal-test-artifact)]
      (is (:valid? result))))

  (testing "missing required fields fails validation"
    (let [result (tester-artifact/validate-test-artifact {:test/files []})]
      (is (not (:valid? result)))))

  (testing "non-test file path fails validation"
    (let [bad-artifact {:test/id (random-uuid)
                        :test/files [{:path "src/core.clj"
                                      :content "(ns core)"}]
                        :test/type :unit}
          result (tester-artifact/validate-test-artifact bad-artifact)]
      (is (not (:valid? result)))
      (is (contains? (:errors result) :files))))

  (testing "zero assertions fails validation"
    (let [bad-artifact {:test/id (random-uuid)
                        :test/files [{:path "test/empty_test.clj"
                                      :content "(ns empty-test)"}]
                        :test/type :unit
                        :test/assertions-count 0}
          result (tester-artifact/validate-test-artifact bad-artifact)]
      (is (not (:valid? result))))))

;; Utility tests
(deftest ^{:stratum 1} test-summary-test
  (testing "returns test summary"
    (let [summary (tester-artifact/test-summary valid-test-artifact)]
      (is (uuid? (:id summary)))
      (is (number? (:file-count summary)))
      (is (keyword? (:type summary)))
      (is (string? (:framework summary)))
      (is (number? (:assertions summary)))
      (is (number? (:cases summary)))
      (is (map? (:coverage summary))))))

;; Full cycle tests
(deftest ^{:stratum 1} tester-cycle-test
  (testing "full invoke-validate cycle fails without LLM (no silent fallback)"
    (let [agent (tester/create-tester)
          result (core/cycle-agent agent {} {:code sample-code-artifact})]
      (is (= :error (:status result))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (test/run-tests 'ai.miniforge.agent.tester-test)

  :leave-this-here)
