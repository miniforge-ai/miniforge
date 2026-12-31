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
(ns ai.miniforge.pr-lifecycle.pr-poller-test
  (:require
   [ai.miniforge.pr-lifecycle.pr-poller :as sut]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.gh-comment-fixtures :refer [gh-answering]]
   [babashka.process :as process]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} current-github-login-test
  (testing "returns the trimmed login on success"
    (with-redefs [sut/run-gh (fn [_args _wt] (dag/ok {:output "  octocat\n"}))]
      (is (= "octocat" (sut/current-github-login "/tmp/repo")))))
  (testing "returns nil when gh errors (e.g. unauthenticated)"
    (with-redefs [sut/run-gh (fn [_args _wt] (dag/err :gh-command-failed "not logged in"))]
      (is (nil? (sut/current-github-login "/tmp/repo")))))
  (testing "returns nil on blank output"
    (with-redefs [sut/run-gh (fn [_args _wt] (dag/ok {:output "   "}))]
      (is (nil? (sut/current-github-login "/tmp/repo"))))))

(def ^{:stratum 0} gh-comment
  {:id 1 :body "Please fix" :created_at "2026-04-01T12:00:00Z" :path "src/core.clj"
   :line 42 :user {:login "reviewer"} :author_association "MEMBER"})

(deftest ^{:stratum 0} comments-since-test
  (testing "returns comments strictly newer than the watermark"
    (let [comments [{:comment/created-at "2026-04-01T12:00:00Z" :comment/id 1}
                    {:comment/created-at "2026-04-01T12:05:00Z" :comment/id 2}]]
      (is (= [2]
             (mapv :comment/id
                   (sut/comments-since comments "2026-04-01T12:00:00Z")))))))

(defn- ^{:stratum 0} gh-pr
  "PR `pr-number` in `state`, with the fields gh can tell about it."
  [pr-number state]
  {:number pr-number :url (str "https://github.com/acme/app/pull/" pr-number)
   :title "Add a poller" :headRefName "feat/poller" :headRefOid "abc123"
   :updatedAt "2026-12-01T00:00:00Z" :isCrossRepository false :state state})

(defn- ^{:stratum 0} gh-viewing
  "A `run-gh` stand-in for `gh pr view <number> --json <fields>`: answers
   with the asked-for fields of that PR in `prs`, or with the text `prs`
   holds for it, and fails for any other number."
  [prs]
  (fn [[_gh _pr _view pr-number _json fields] _worktree-path]
    (let [pr (get prs pr-number)]
      (cond
        (nil? pr)    (dag/err :gh-command-failed (str "no PR " pr-number))
        (string? pr) (dag/ok {:output pr})
        :else        (dag/ok {:output (json/generate-string
                                       (select-keys pr (map keyword (str/split fields #","))))})))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-poll-prs-returns-the-open-ones-or-fails
  (let [poll (fn [prs pr-numbers]
               (with-redefs [sut/run-gh (gh-viewing prs)]
                 (sut/poll-prs "/tmp/repo" pr-numbers)))]
    (testing "given an open, a closed and a merged PR → the open one, in poll-open-prs's shape"
      (let [prs    {"1" (gh-pr 1 "OPEN") "2" (gh-pr 2 "CLOSED") "3" (gh-pr 3 "MERGED")}
            listed (with-redefs [sut/run-gh (fn [_args _worktree-path]
                                              (dag/ok {:output (json/generate-string [(gh-pr 1 "OPEN")])}))]
                     (sut/poll-open-prs "/tmp/repo" "octocat"))]
        (is (dag/ok? listed))
        (is (= listed (poll prs #{1 2 3})))))
    (testing "given no numbers → no PRs"
      (is (= (dag/ok {:prs []}) (poll {} #{}))))
    (testing "given a lookup that fails → gh's error, not the PRs that were found"
      (is (= (dag/err :gh-command-failed "no PR 2")
             (poll {"1" (gh-pr 1 "OPEN")} #{1 2}))))
    (testing "given a reply that cannot be read → an error naming the PR, not a closed PR"
      (doseq [[reply pr] {"not JSON"          "<html>"
                          "blank"             ""
                          "missing a field"   (dissoc (gh-pr 2 "OPEN") :url)
                          "missing the state" (dissoc (gh-pr 2 "OPEN") :state)
                          "a null state"      (gh-pr 2 nil)
                          "an unknown state"  (gh-pr 2 "DRAFT")}]
        (testing reply
          (let [result (poll {"1" (gh-pr 1 "OPEN") "2" pr} #{1 2})]
            (is (dag/err? result))
            (is (= 2 (get-in result [:error :data :pr-number])))
            (is (empty? (dissoc (get-in result [:error :data])
                                :pr-number :bytes :line :column :found)))))))))

(deftest ^{:stratum 1} test-a-polled-pr-says-where-its-head-is
  (doseq [[given pr expected] [["a head in the repository" (gh-pr 1 "OPEN") false]
                               ["a head in a fork" (assoc (gh-pr 1 "OPEN") :isCrossRepository true) true]
                               ["no answer to it" (dissoc (gh-pr 1 "OPEN") :isCrossRepository) nil]]]
    (testing (str "given " given " → :pr/cross-repository? " expected ", from the lookup that gives :pr/url")
      (let [listed (with-redefs [sut/run-gh (fn [_ _] (dag/ok {:output (json/generate-string [pr])}))]
                     (sut/poll-open-prs "/tmp/repo" "octocat"))
            looked (with-redefs [sut/run-gh (gh-viewing {"1" pr})]
                     (sut/poll-prs "/tmp/repo" #{1}))]
        (doseq [result [listed looked]
                :let [{:pr/keys [url] :as record} (first (:prs (:data result)))]]
          (is (= ["https://github.com/acme/app/pull/1" expected] [url (:pr/cross-repository? record)]))
          (is (contains? record :pr/cross-repository?)))))))

(deftest ^{:stratum 1} test-a-pr-whose-head-place-is-not-a-boolean-fails-the-poll
  (testing "given gh's isCrossRepository as \"no\" → both the list and the lookup fail as gh output unparseable"
    (let [pr     (assoc (gh-pr 1 "OPEN") :isCrossRepository "no")
          listed (with-redefs [sut/run-gh (fn [_ _] (dag/ok {:output (json/generate-string [pr])}))]
                   (sut/poll-open-prs "/tmp/repo" "octocat"))
          looked (with-redefs [sut/run-gh (gh-viewing {"1" pr})]
                   (sut/poll-prs "/tmp/repo" #{1}))]
      (is (= [:gh-output-unparseable :gh-output-unparseable]
             (map (comp :code :error) [listed looked]))))))

(deftest ^{:stratum 1} test-a-poll-reads-both-comment-lists-or-fails
  (let [watermarks (sut/empty-watermarks "acme/app")
        poll (fn [lists]
               (with-redefs [process/shell (gh-answering lists)]
                 (sut/poll-pr-for-new-comments "/tmp/repo" 7 watermarks nil)))]
    (testing "given both lists → each new comment, typed by its list, and the watermark at the latest"
      (let [{:keys [new-comments watermarks]} (:data (poll {"pulls" [gh-comment] "issues" []}))]
        (is (= [[1 :review-comment "src/core.clj" 42 "reviewer" "MEMBER"]]
               (mapv (juxt :comment/id :comment/type :comment/path :comment/line
                           :comment/author :comment/author-association)
                     new-comments)))
        (is (= "2026-04-01T12:00:00Z" (get-in watermarks [:prs 7 :last-seen-at])))))
    (testing "given either list unreadable → an error, not a PR with no new comments"
      (doseq [lists [{"issues" [gh-comment]} {"pulls" [gh-comment]}]]
        (is (dag/err? (poll lists)) (pr-str (keys lists)))))))
