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
(ns ai.miniforge.cli.workflow-runner.display-result-document-test
  "The `--output json` documents: the result document holds plain values a
   caller reads, every key present, and none of the run context's handles
   or paths; the error document has N5 §8.4.4's shape."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.workflow-runner.display-result-document :as sut]
   [ai.miniforge.response.interface :as response]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private document-keys
  #{"workflow/id" "workflow/version" "execution/id" "execution/status"
    "execution/started-at" "execution/ended-at" "execution/phases"
    "execution/failed-task-ids" "execution/pr-urls" "execution/metrics"
    "execution/errors"})

(def ^{:stratum 0} ^:private run-result
  ;; Shaped like a run's context: epoch millis and an Instant for its times,
  ;; and handles and a host path the document leaves out.
  {:execution/workflow-id      :standard-sdlc
   :execution/workflow-version "2.1.0"
   :execution/id               #uuid "00000000-0000-0000-0000-000000000002"
   :execution/status           :failed
   :execution/started-at       1798156800000
   :execution/ended-at         (java.time.Instant/parse "2026-12-25T00:00:05Z")
   :execution/phase-results    {:plan      {:status :success :duration-ms 1200}
                                :implement {:status :failed :metrics {:duration-ms 3400}}}
   :execution/dag-result       {:failed-task-ids [:task-b]}
   :execution/dag-pr-infos     [{:pr/url "https://github.com/example/repo/pull/7"}]
   :execution/metrics          {:tokens 900 :cost-usd 0.25 :duration-ms 4600}
   :execution/errors           [{:type :dag-execution-failed :message "Task task-b failed" :data {:x 1}}
                                "a bare message"]
   :execution/opts             {:event-stream (atom {})}
   :execution/logger           inc
   :execution/worktree-path    "/private/tmp/host-worktree"})

(deftest ^{:stratum 0} test-an-anomaly-s-error-document
  (testing "given an anomaly → its category the code, its message the message,
            and its other data the details, as plain values"
    (let [thrown (try (response/throw-anomaly! :anomalies.llm/timeout "LLM call timed out"
                                               {:anomaly.llm/model :sonnet :attempts [1 2]})
                      (catch Exception e e))
          doc    (json/parse-string (json/generate-string (sut/error-document thrown)))
          error  (get doc "error")]
      (is (= #{"error"} (set (keys doc))))
      (is (= "anomalies.llm/timeout" (get error "code")) "the namespace is kept: :anomalies/timeout is another code")
      (is (= "LLM call timed out" (get error "message")))
      (is (= "sonnet" (get-in error ["details" "anomaly.llm/model"])))
      (is (= [1 2] (get-in error ["details" "attempts"])))
      (is (string? (get-in error ["details" "anomaly/id"])) "a uuid is text")
      (is (string? (get-in error ["details" "anomaly/timestamp"])) "an Instant is text")
      (is (not (contains? (get error "details") "anomaly/category")))
      (is (not (contains? (get error "details") "anomaly/message"))))))

(deftest ^{:stratum 0} test-a-canonical-anomaly-s-error-document
  (testing "given a canonical anomaly thrown with throw+, as the runner throws
            one → its subtype the code, else its type"
    (let [thrown (fn [a] (try+ (throw+ a) (catch Object _ (:throwable &throw-context))))
          plain  (sut/error-document (thrown (anomaly/anomaly :unavailable "Checkpoint root is not writable"
                                                              {:path "/x"})))
          sub    (sut/error-document (thrown (anomaly/sub-anomaly :fault :anomalies.gate/validation-failed
                                                                  "Gate failed" {})))]
      (is (= "unavailable" (get-in plain [:error :code])))
      (is (= "Checkpoint root is not writable" (get-in plain [:error :message])))
      (is (= {"path" "/x"} (get-in plain [:error :details "anomaly/data"])))
      (is (not-any? #(contains? (get-in plain [:error :details]) %) ["anomaly/type" "anomaly/message"]))
      (is (= "anomalies.gate/validation-failed" (get-in sub [:error :code])))
      (is (not-any? #(contains? (get-in sub [:error :details]) %) ["anomaly/type" "anomaly/subtype"])))))

(deftest ^{:stratum 0} test-another-throw-s-error-document
  (testing "given a throw that is not an anomaly → unclassified, with its
            message and its ex-data, or no details"
    (is (= {:error {:code "unclassified" :message "disk full" :details {"path" "/x"}}}
           (sut/error-document (ex-info "disk full" {:path "/x"}))))
    (is (= {:error {:code "unclassified" :message "boom" :details {}}}
           (sut/error-document (RuntimeException. "boom"))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-result-document-carries-what-a-caller-reads
  (testing "given a finished run → its identity, status, times, phases, failed
            tasks, PR URLs, metrics and errors, as plain JSON values"
    (let [doc (json/parse-string (json/generate-string (sut/result-document run-result)))]
      (is (= document-keys (set (keys doc))))
      (is (= "standard-sdlc" (get doc "workflow/id")))
      (is (= "2.1.0" (get doc "workflow/version")))
      (is (= "00000000-0000-0000-0000-000000000002" (get doc "execution/id")))
      (is (= "failed" (get doc "execution/status")))
      (is (= "2026-12-25T00:00:00Z" (get doc "execution/started-at")) "epoch millis")
      (is (= "2026-12-25T00:00:05Z" (get doc "execution/ended-at")) "an Instant")
      (is (= #{{"phase" "plan" "outcome" "completed" "duration-ms" 1200}
               {"phase" "implement" "outcome" "failure" "duration-ms" 3400}}
             (set (get doc "execution/phases"))))
      (is (= ["task-b"] (get doc "execution/failed-task-ids")))
      (is (= ["https://github.com/example/repo/pull/7"] (get doc "execution/pr-urls")))
      (is (= {"tokens" 900 "cost-usd" 0.25 "duration-ms" 4600
              "tokens-unavailable" false "cost-unavailable" false}
             (get doc "execution/metrics")))
      (is (= [{"code" "dag-execution-failed" "message" "Task task-b failed"}
              {"code" "unclassified" "message" "a bare message"}]
             (get doc "execution/errors"))))))

(deftest ^{:stratum 1} test-the-result-document-leaves-out-handles-and-paths
  (testing "given a context holding an atom, a fn and a host path → none of
            them reaches the document"
    (let [text (json/generate-string (sut/result-document run-result))]
      (is (not (str/includes? text "clojure.lang")))
      (is (not (str/includes? text "/private/tmp")))
      (is (not (str/includes? text "opts"))))))

(deftest ^{:stratum 1} test-an-empty-result-still-has-every-key
  (testing "given a value the run did not record → null or an empty list, so
            the keys are the same for every run"
    (let [doc (json/parse-string (json/generate-string (sut/result-document {})))]
      (is (= document-keys (set (keys doc))))
      (is (nil? (get doc "execution/status")))
      (is (nil? (get doc "execution/metrics")))
      (is (= [] (get doc "execution/phases")))
      (is (= [] (get doc "execution/errors"))))))
