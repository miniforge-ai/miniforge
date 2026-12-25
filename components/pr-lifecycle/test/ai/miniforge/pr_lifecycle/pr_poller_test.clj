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
   [babashka.process :as process]
   [cheshire.core :as json]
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

(defn ^{:stratum 0} gh-answering
  "A babashka.process/shell stand-in for `gh api --paginate --slurp`: each
   comment list is answered as one page from `lists`, keyed by \"pulls\"
   and \"issues\"; a list missing from `lists` fails."
  [lists]
  (fn [_opts & args]
    (if-let [page (get lists (second (re-find #"/(pulls|issues)/" (last args))))]
      {:exit 0 :out (json/generate-string [page]) :err ""}
      {:exit 1 :out "" :err "gh failed"})))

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

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} poll-pr-for-new-comments-test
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
