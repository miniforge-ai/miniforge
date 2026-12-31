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
(ns ai.miniforge.pr-lifecycle.gh-output-test
  "gh output a reader could not read stays out of the error and out of the
   log: the error names the output's size and where or what the reader
   found, and the monitors log only an error's code and message."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.pr-lifecycle.ci-checks :as ci-checks]
   [ai.miniforge.pr-lifecycle.ci-monitor :as ci-monitor]
   [ai.miniforge.pr-lifecycle.gh-output :as sut]
   [ai.miniforge.pr-lifecycle.github :as github]
   [ai.miniforge.pr-lifecycle.github-conversation :as conversation]
   [ai.miniforge.pr-lifecycle.github-review-threads :as review-threads]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.pr-poller :as poller]
   [ai.miniforge.pr-lifecycle.pr-reviews :as pr-reviews]
   [ai.miniforge.pr-lifecycle.review-monitor :as review-monitor]
   [ai.miniforge.pr-lifecycle.review-scheduler :as review-scheduler]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.process :as process]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private marker
  "Text that stands for a PR's comment or review text. It has no hyphen, so
   the JSON parser would quote all of it as an unrecognized token."
  "SecretReviewText7f3a")

(defn- ^{:stratum 0} gh-printing
  "A `ci-checks/run-gh-command` stand-in whose every command prints `output`."
  [output]
  (fn [_args _worktree-path] (dag/ok {:output output})))

(deftest ^{:stratum 0} test-the-helpers-keep-only-sizes-positions-and-types
  (testing "given multibyte output → its UTF-8 length"
    (is (= 2 (sut/byte-count "é")))
    (is (= 0 (sut/byte-count nil))))
  (testing "given a parser message with no position → no position"
    (is (= {} (sut/parse-position (ex-info "no position here" {})))))
  (testing "given a quoted source that holds a position, and a byte offset at the end → no position"
    (is (= {} (sut/parse-position
               (ex-info "Unrecognized token 'x'\n at [Source: (String)\"line: 9, column: 9]\"; byte offset: #5]" {})))))
  (testing "given a quoted source that holds a position, and a position at the end → the one at the end"
    (is (= {:line 1 :column 32}
           (sut/parse-position
            (ex-info "Unrecognized token 'x'\n at [Source: (String)\"line: 9, column: 9]\"; line: 1, column: 32]" {})))))
  (testing "given parsed values → their JSON type names"
    (is (= ["object" "array" "string" "number" "boolean" "null"]
           (map sut/json-type [{} [] "s" 1 true nil])))))

(deftest ^{:stratum 0} test-an-error-or-interrupt-reading-a-pr-lookup-is-thrown-on
  (with-redefs [process/shell (fn [_opts & _] {:exit 0 :out "{}" :err ""})]
    (testing "given a reply whose reading throws an Error → poll-prs throws it"
      (with-redefs [json/parse-string-strict (fn [& _] (throw (StackOverflowError. "deep")))]
        (is (thrown? StackOverflowError (poller/poll-prs "/wt" [7])))))
    (testing "given a reply whose reading is interrupted → poll-prs throws it with the flag set"
      (with-redefs [json/parse-string-strict (fn [& _] (throw (InterruptedException. "stop")))]
        (let [thrown (try (poller/poll-prs "/wt" [7]) nil
                          (catch InterruptedException e e))
              flagged? (Thread/interrupted)]
          (is (instance? InterruptedException thrown))
          (is (true? flagged?)))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private not-json
  "A comment list that is not JSON: the parser stops at the marker."
  (str "[[{\"body\": " marker "}]]"))

(def ^{:stratum 1} ^:private not-json-object
  "A reply object that is not JSON: the parser stops at the marker. The
   site-8 readers use the lazy parse, which reads a top-level array only
   as far as it is used, so the fault is reached through a reply whose top
   level is an object, as GitHub's are for these calls."
  (str "{\"body\": " marker "}"))

(defn- ^{:stratum 1} mentions-marker?
  [x]
  (str/includes? (pr-str x) marker))

(defn- ^{:stratum 1} at-the-marker?
  "Whether error `data` puts the parser on line 1 of the one-line `text`, at
   the marker. Jackson releases differ on the column: some give where the
   marker starts, others where they stopped reading it, just past its end."
  [text data]
  (let [start (inc (str/index-of text marker))]
    (and (= 1 (:line data))
         (contains? #{start (+ start (count marker))} (:column data)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-output-that-is-not-json-is-described-not-quoted
  (testing "given a comment list the parser refuses → an error naming size and position, without the text"
    (with-redefs [ci-checks/run-gh-command (gh-printing not-json)]
      (let [result (pr-reviews/fetch-comments "/wt" 7)]
        (is (= :gh-output-unparseable (get-in result [:error :code])))
        (is (= (messages/system-t :gh-output/not-json) (get-in result [:error :message])))
        (is (= {:bytes (count not-json)} (dissoc (get-in result [:error :data]) :line :column)))
        (is (at-the-marker? not-json (get-in result [:error :data])))
        (is (not (mentions-marker? result))))))
  (testing "given checks output the parser refuses → the same, from ci-checks"
    (let [result (ci-checks/parse-checks-json not-json)]
      (is (= (count not-json) (get-in result [:error :data :bytes])))
      (is (not (mentions-marker? result)))))
  (testing "given a PR list the parser refuses → a :json-parse-error, without the text"
    (with-redefs [process/shell (fn [_opts & _] {:exit 0 :out not-json :err ""})]
      (let [result (poller/poll-open-prs "/wt" "me")]
        (is (= :json-parse-error (get-in result [:error :code])))
        (is (= (count not-json) (get-in result [:error :data :bytes])))
        (is (not (mentions-marker? result))))))
  (testing "given a review list the parser refuses → a :json-parse-error naming size and position, without the text"
    (with-redefs [process/shell (fn [_opts & _] {:exit 0 :out not-json :err ""})]
      (let [result (review-scheduler/existing-review-shas "/wt" 7 "me")]
        (is (= :json-parse-error (get-in result [:error :code])))
        (is (= {:bytes (count not-json)} (dissoc (get-in result [:error :data]) :line :column)))
        (is (at-the-marker? not-json (get-in result [:error :data])))
        (is (not (mentions-marker? result))))))
  (testing "given a PR lookup the parser refuses → an error naming the PR, size and position, without the text"
    (with-redefs [process/shell (fn [_opts & _] {:exit 0 :out not-json :err ""})]
      (let [result (poller/poll-prs "/wt" [7])]
        (is (= :gh-output-unparseable (get-in result [:error :code])))
        (is (= {:pr-number 7 :bytes (count not-json)}
               (dissoc (get-in result [:error :data]) :line :column)))
        (is (at-the-marker? not-json (get-in result [:error :data])))
        (is (not (mentions-marker? result))))))
  (testing "given a PR lookup whose JSON is not a PR → an error naming the PR and size, without the text"
    (let [reply (str "{\"title\": \"" marker "\"}")]
      (with-redefs [process/shell (fn [_opts & _] {:exit 0 :out reply :err ""})]
        (let [result (poller/poll-prs "/wt" [7])]
          (is (= :gh-output-unparseable (get-in result [:error :code])))
          (is (= (messages/system-t :poller/unusable-pr-reply {:pr-number 7})
                 (get-in result [:error :message])))
          (is (= {:pr-number 7 :bytes (count reply)} (get-in result [:error :data])))
          (is (not (mentions-marker? result))))))))

(deftest ^{:stratum 2} test-json-of-the-wrong-shape-names-where-and-what
  (testing "given an object where a page should be → that page's index and type"
    (with-redefs [ci-checks/run-gh-command (gh-printing (str "[[], {\"body\": \"" marker "\"}]"))]
      (let [result (pr-reviews/fetch-comments "/wt" 7)]
        (is (= {:page 1 :found "object"} (dissoc (get-in result [:error :data]) :bytes)))
        (is (not (mentions-marker? result))))))
  (testing "given a page item that is not a comment → its page, its index and its type"
    (with-redefs [ci-checks/run-gh-command (gh-printing (str "[[\"" marker "\"]]"))]
      (is (= {:page 0 :item 0 :found "string"}
             (dissoc (get-in (pr-reviews/fetch-comments "/wt" 7) [:error :data]) :bytes)))))
  (testing "given reviews that are not a list → the type found"
    (with-redefs [ci-checks/run-gh-command (gh-printing (str "{\"reviews\": \"" marker "\"}"))]
      (let [result (pr-reviews/fetch-pr-reviews "/wt" 7)]
        (is (= {:reviews "string"} (dissoc (get-in result [:error :data]) :bytes)))
        (is (not (mentions-marker? result))))))
  (testing "given a PR list whose JSON is not of PRs → an error naming its size, without the text"
    (let [listed (str "[{\"title\": \"" marker "\"}]")]
      (with-redefs [process/shell (fn [_opts & _] {:exit 0 :out listed :err ""})]
        (let [result (poller/poll-open-prs "/wt" "me")]
          (is (= :gh-output-unparseable (get-in result [:error :code])))
          (is (= (messages/system-t :poller/unusable-pr-list) (get-in result [:error :message])))
          (is (= {:bytes (count listed)} (get-in result [:error :data])))
          (is (not (mentions-marker? result)))))))
  (testing "given a PR lookup whose state is none GitHub has → the state's type, without its text"
    (let [reply (json/generate-string {:number 7 :url "https://github.com/acme/app/pull/7"
                                       :title "T" :headRefName "b" :headRefOid "abc123"
                                       :updatedAt "2026-12-01T00:00:00Z" :state marker})]
      (with-redefs [process/shell (fn [_opts & _] {:exit 0 :out reply :err ""})]
        (let [result (poller/poll-prs "/wt" [7])]
          (is (= (messages/system-t :poller/unknown-pr-state {:pr-number 7})
                 (get-in result [:error :message])))
          (is (= {:pr-number 7 :bytes (count reply) :found "string"} (get-in result [:error :data])))
          (is (not (mentions-marker? result)))))))
  (doseq [listed ["{}" "\"\""]]
    (testing (str "given a PR list that is JSON but not a list, " listed " → an error, not an empty list")
      (with-redefs [process/shell (fn [_opts & _] {:exit 0 :out listed :err ""})]
        (let [result (poller/poll-open-prs "/wt" "me")]
          (is (= :gh-output-unparseable (get-in result [:error :code])))
          (is (= (messages/system-t :poller/unusable-pr-list) (get-in result [:error :message])))
          (is (= {:bytes (count listed)} (get-in result [:error :data])))))))
  (doseq [reviews [(str "{\"body\": \"" marker "\"}") (str "\"" marker "\"") "[1,2]" "7"]]
    (testing (str "given review output that is JSON but not a list of reviews, " (count reviews)
                  " bytes → an error naming its size, without the text")
      (with-redefs [process/shell (fn [_opts & _] {:exit 0 :out reviews :err ""})]
        (let [result (review-scheduler/existing-review-shas "/wt" 7 "me")]
          (is (= :gh-output-unparseable (get-in result [:error :code])))
          (is (= (messages/system-t :review/unusable-review-list) (get-in result [:error :message])))
          (is (= {:bytes (count reviews)} (get-in result [:error :data])))
          (is (not (mentions-marker? result)))))))
  (testing "given two review pages, the second not JSON → the size and position of the joined pages"
    (let [pages (str "[{\"body\": \"a\"}]\n[" marker "]")
          joined (str "[{\"body\": \"a\"}," marker "]")]
      (with-redefs [process/shell (fn [_opts & _] {:exit 0 :out pages :err ""})]
        (let [result (review-scheduler/existing-review-shas "/wt" 7 "me")
              {:keys [bytes line column]} (get-in result [:error :data])]
          (is (= :json-parse-error (get-in result [:error :code])))
          (is (= (count joined) bytes))
          (is (= 1 line))
          (is (<= column bytes))
          (is (not (mentions-marker? result)))))))
  (testing "given checks output that is not an array → the type found"
    (let [result (ci-checks/parse-checks-json (str "{\"name\": \"" marker "\"}"))]
      (is (= {:found "object"} (dissoc (get-in result [:error :data]) :bytes)))
      (is (not (mentions-marker? result))))))

(deftest ^{:stratum 2} test-the-poller-logs-a-failed-read-without-the-output
  (testing "given comments the parser refuses → one warn naming the code, without the text"
    (let [[logger entries] (log/collecting-logger {:min-level :trace})]
      (with-redefs [ci-checks/run-gh-command (gh-printing not-json)]
        (is (dag/err? (poller/poll-pr-for-new-comments "/wt" 7 {} logger))))
      (is (= [{:code :gh-output-unparseable :message (messages/system-t :gh-output/not-json)}]
             (map #(get-in % [:data :error]) (filter #(= :poller/fetch-failed (:log/event %)) @entries))))
      (is (not (mentions-marker? @entries))))))

(deftest ^{:stratum 2} test-the-monitors-log-only-an-errors-code-and-message
  (let [carrying (dag/err :gh-command-failed "gh failed" {:raw marker})]
    (testing "given a review poll whose read failed with data → the log has the code and message only"
      (let [[logger entries] (log/collecting-logger {:min-level :trace})]
        (#'review-monitor/failed-poll logger 7 "me" [carrying (dag/ok {})])
        (is (= [[{:code :gh-command-failed :message "gh failed"}]]
               (map #(get-in % [:data :errors]) @entries)))
        (is (not (mentions-marker? @entries)))))
    (testing "given a CI poll whose read failed with data → the log has the code and message only"
      (let [[logger entries] (log/collecting-logger {:min-level :trace})
            monitor (atom {:dag-id "d" :run-id "r" :task-id "t" :pr-number 7 :worktree-path "/wt"})]
        (with-redefs [ci-checks/get-pr-checks (constantly carrying)]
          (ci-monitor/poll-ci-status monitor logger))
        (is (= [{:code :gh-command-failed :message "gh failed"}]
               (map #(get-in % [:data :error]) (filter #(= :ci/poll-failed (:log/event %)) @entries))))
        (is (not (mentions-marker? @entries)))))))

(deftest ^{:stratum 2} test-github-replies-the-parser-refuses-are-described-not-quoted
  (let [size {:bytes (count not-json-object)}]
    ;; graphql-query and reply-to-comment run gh through release/run-bounded
    ;; (github/run-gh-command); post-review! runs it through process/shell.
    (with-redefs [release/run-bounded (fn [_args _opts] {:exit 0 :out not-json-object :err ""})
                  process/shell (fn [_opts & _] {:exit 0 :out not-json-object :err ""})]
      (testing "given a GraphQL reply the parser refuses → its size and position, without the text"
        (let [result (github/graphql-query "query { viewer { login } }" "/wt")]
          (is (= :json-parse-error (get-in result [:error :code])))
          (is (= size (dissoc (get-in result [:error :data]) :line :column)))
          (is (at-the-marker? not-json-object (get-in result [:error :data])))
          (is (not (mentions-marker? result)))))
      (testing "given a comment reply's response the parser refuses → its size and position, without the text"
        (let [result (github/reply-to-comment "/wt" 7 42 "Fixed")]
          (is (= :json-parse-error (get-in result [:error :code])))
          (is (= size (dissoc (get-in result [:error :data]) :line :column)))
          (is (at-the-marker? not-json-object (get-in result [:error :data])))
          (is (not (mentions-marker? result)))))
      (testing "given a posted review's response the parser refuses → its size and position, without the text"
        (let [result (github/post-review! "/wt" 7 "abc123" "Summary" [])]
          (is (= :json-parse-error (get-in result [:error :code])))
          (is (= size (dissoc (get-in result [:error :data]) :line :column)))
          (is (at-the-marker? not-json-object (get-in result [:error :data])))
          (is (not (mentions-marker? result))))))
    (testing "given a review comment lookup the parser refuses → its size and position, without the text"
      (let [run-command (fn [args _worktree-path]
                          (dag/ok {:output (if (= "git" (first args))
                                             "https://github.com/acme/app.git"
                                             not-json-object)}))
            graphql-query (fn [& _] (dag/err :graphql-not-expected "the lookup stops at the root comment"))
            result (review-threads/get-thread-id run-command graphql-query "/wt" 7 42)]
        (is (= :json-parse-error (get-in result [:error :code])))
        (is (= size (dissoc (get-in result [:error :data]) :line :column)))
        (is (at-the-marker? not-json-object (get-in result [:error :data])))
        (is (not (mentions-marker? result)))))))

(deftest ^{:stratum 2} test-a-failed-reply-is-logged-without-the-output
  (testing "given a comment reply's response the parser refuses → neither the error nor the warn holds the text"
    (let [[logger entries] (log/collecting-logger {:min-level :trace})]
      (with-redefs [release/run-bounded (fn [_args _opts] {:exit 0 :out not-json-object :err ""})]
        (let [result (conversation/link-fix-pr-to-comment "/wt" 7 42 9 logger)]
          (is (= :reply-failed (get-in result [:error :code])))
          (is (not (mentions-marker? result)))))
      (is (= [:json-parse-error]
             (map #(get-in % [:data :error :code])
                  (filter #(= :github/reply-failed (:log/event %)) @entries))))
      (is (not (mentions-marker? @entries))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
