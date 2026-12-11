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
(ns ai.miniforge.pr-lifecycle.monitor-fix-reply-test
  "A change request the monitor fixes gets one reply, naming the commit
   the fix pushed; one whose fix session changed the git configuration
   quarantines the checkout, and the next request runs no git command;
   so does one to a restarted monitor whose checkout has no approved git
   configuration.
   The monitor runs as in production: fix lock and guard, budget files,
   fix loop and its review-thread follow-up, with git committing and
   pushing to a local origin. A canned generate-fn stands in for the LLM,
   and gh is faked where it would call GitHub."
  (:require
   [ai.miniforge.config.interface :as mf-config]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.events :as events]
   [ai.miniforge.pr-lifecycle.fix-loop-fixtures :refer [git-commands]]
   [ai.miniforge.pr-lifecycle.github :as github]
   [ai.miniforge.pr-lifecycle.monitor-handlers :as handlers]
   [ai.miniforge.pr-lifecycle.monitor-state :as state]
   [ai.miniforge.pr-lifecycle.pr-poller :as poller]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git!
  "Run git in `dir` in the local git env; return stdout trimmed."
  [dir & args]
  (str/trim (:out (apply process/sh {:dir (str dir) :env (release/local-git-env)} "git" args))))

(def ^{:stratum 0} change-request
  "A reviewer's inline comment asking for a change, as the classifier
   hands it to the monitor."
  {:category :change-request
   :comment {:comment/id 31 :comment/body "Please reword the README"
             :comment/author "alice" :comment/author-association "MEMBER"
             :comment/created-at "2026-12-01T00:00:00Z" :comment/type :review-comment
             :comment/path "README" :comment/line 1}})

(def ^{:stratum 0} issue-change-request
  "The same request left as a PR conversation comment, which has no
   review thread."
  {:category :change-request
   :comment {:comment/id 41 :comment/body "Please reword the README"
             :comment/author "alice" :comment/author-association "MEMBER"
             :comment/created-at "2026-12-01T00:00:00Z" :comment/type :issue-comment}})

(defn- ^{:stratum 0} pr-reply
  "The handler's reply on the PR for a fix pushed as `sha`."
  [sha]
  (str "Addressed in commit " sha ".\n\n---\n*Fixed by miniforge's autonomous PR monitor.*"))

(defn- ^{:stratum 0} generate-fix
  "The monitor's generate-fn: no text answers, and for a fix task a fix
   that rewrites README."
  ([_prompt] nil)
  ([_task _ctx] {:artifact {:code/files [{:path "README" :content "reworded\n" :action :modify}]}
                 :tokens 1}))

(defn- ^{:stratum 0} fake-gh
  "gh answering as GitHub does for one fix's follow-up and the handler's
   reply, recording in `writes` each write gh is asked for, refused or
   not. With `thread-reply?` false, GitHub refuses the in-thread reply."
  [writes thread-reply?]
  (fn [args _dir]
    (let [line (str/join " " args)
          ok   #(dag/ok {:output (json/generate-string %)})]
      (cond
        (str/ends-with? (str (nth args 2 nil)) "/replies")
        (do (swap! writes conj [:thread-reply (nth args 2) (last args)])
            (if thread-reply?
              (ok {:id 900 :html_url "https://github.com/acme/app/pull/7#discussion_r900"})
              (dag/err :gh-command-failed "HTTP 404: Not Found")))

        (= ["gh" "pr" "comment"] (take 3 args))
        (do (swap! writes conj [:pr-comment (nth args 3) (last args)])
            (dag/ok {:output ""}))

        (str/includes? line "resolveReviewThread")
        (do (swap! writes conj [:resolve (last args)])
            (ok {:data {:resolveReviewThread {:thread {:id "PRRT_31" :isResolved true}}}}))

        (str/includes? line "reviewThreads")
        (ok {:data {:repository {:pullRequest {:reviewThreads
                                               {:nodes [{:id "PRRT_31" :isResolved false
                                                         :comments {:nodes [{:databaseId 31}]}}]
                                                :pageInfo {:hasNextPage false}}}}}})

        (str/includes? line "remote.origin.url") (dag/ok {:output "https://github.com/acme/app.git"})
        (str/includes? line "pulls/comments/31") (ok {:id 31})
        :else (dag/err :gh-command-failed (str "unexpected gh call: " line))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} poisoning-fix
  "The monitor's generate-fn for a fix session that points origin at an
   ssh URL and sets core.sshCommand to a command creating `marker`: the
   next ls-remote would run it."
  [dir marker]
  (fn
    ([_prompt] nil)
    ([task ctx]
     (git! dir "remote" "set-url" "origin" "ssh://git@example.invalid/acme/app.git")
     (git! dir "config" "core.sshCommand" (str "sh -c \"touch '" marker "'\" --"))
     (generate-fix task ctx))))

(defn- ^{:stratum 1} with-pr-checkout
  "Call `f` with a checkout of PR 7's branch feat/x, pushed to a local
   origin, and the poller's map of the PR at that head, under a miniforge
   home of its own."
  [f]
  (let [base   (fs/create-temp-dir {:prefix "monitor-fix-reply-"})
        dir    (str (fs/path base "work"))
        origin (str (fs/path base "origin.git"))]
    (try
      (git! base "init" "-q" "--bare" origin)
      (git! base "init" "-q" "-b" "feat/x" dir)
      (doseq [[k v] {"user.email" "t@example.com" "user.name" "t" "commit.gpgsign" "false"}]
        (git! dir "config" k v))
      (spit (str (fs/path dir "README")) "readme\n")
      (git! dir "add" "README")
      (git! dir "commit" "-q" "-m" "pr head")
      (git! dir "remote" "add" "origin" origin)
      (git! dir "push" "-q" "origin" "feat/x")
      (with-redefs [mf-config/miniforge-home (constantly (str (fs/path base "home")))]
        (f dir {:pr/number 7 :pr/url "https://github.com/acme/app/pull/7" :pr/title "Reword"
                :pr/branch "feat/x" :pr/sha (git! dir "rev-parse" "HEAD")
                :pr/updated-at "2026-12-01T00:00:00Z"}))
      (finally (fs/delete-tree base)))))

(defn- ^{:stratum 1} route-change-request
  "Route `classified` to a new monitor of `dir` while gh answers as
   `fake-gh` does. Returns [result gh-writes events-on-the-monitor's-bus]."
  [dir pr-info classified thread-reply?]
  (let [writes  (atom [])
        bus     (events/create-event-bus)
        monitor (state/create-monitor {:repo-slug "acme/app" :self-author "miniforge[bot]"
                                       :worktree-path dir :generate-fn generate-fix
                                       :event-bus bus})
        gh      (fake-gh writes thread-reply?)]
    (with-redefs [github/run-gh-command gh
                  poller/run-gh gh]
      [(handlers/route-comment monitor pr-info classified) @writes (:events @bus)])))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} fix-reply-names-the-pushed-commit-test
  (with-pr-checkout
    (fn [dir pr-info]
      (let [[result writes bus-events] (route-change-request dir pr-info change-request true)
            sha (git! dir "rev-parse" "HEAD")]
        (testing "the fix is committed and pushed"
          (is (:success? result))
          (is (= sha (:commit-sha result) (git! dir "rev-parse" "origin/feat/x"))))
        (testing "the comment's thread gets one reply, naming the commit, and is resolved"
          (is (= [[:thread-reply "repos/{owner}/{repo}/pulls/7/comments/31/replies"
                   (str "body=Fixed in commit " sha ".")]
                  [:resolve "threadId=PRRT_31"]]
                 writes)))
        (testing "the fix loop's fix-pushed event names the PR"
          (is (= [7] (map :pr/id (filter #(= :pr/fix-pushed (:event/type %)) bus-events)))))))))

(deftest ^{:stratum 2} fix-reply-falls-back-to-the-pr-test
  (testing "when GitHub refuses the in-thread reply, the PR gets the one reply"
    (with-pr-checkout
      (fn [dir pr-info]
        (let [[result writes] (route-change-request dir pr-info change-request false)
              sha (git! dir "rev-parse" "HEAD")]
          (is (:success? result))
          (is (= [[:thread-reply "repos/{owner}/{repo}/pulls/7/comments/31/replies"
                   (str "body=Fixed in commit " sha ".")]
                  [:pr-comment "7" (pr-reply sha)]]
                 writes)))))))

(deftest ^{:stratum 2} issue-comment-fix-replies-on-the-pr-test
  (testing "an issue comment has no review thread: no thread reply is tried, and the PR gets the one reply"
    (with-pr-checkout
      (fn [dir pr-info]
        (let [[result writes] (route-change-request dir pr-info issue-change-request false)
              sha (git! dir "rev-parse" "HEAD")]
          (is (:success? result))
          (is (= [[:pr-comment "7" (pr-reply sha)]] writes)))))))

(deftest ^{:stratum 2} a-restarted-monitor-runs-no-git-until-approved-test
  (testing "a monitor restarted on a repo with saved state and no approved record: the request is refused with no git command and no reply"
    (with-pr-checkout
      (fn [dir pr-info]
        (poller/save-watermarks! (poller/advance-watermark (poller/empty-watermarks "acme/app")
                                                           7 "2026-12-01T00:00:00Z"))
        (let [[[result writes] commands] (git-commands #(route-change-request dir pr-info change-request true))]
          (is (= :fix-config-unverified (:reason result)))
          (is (= [] commands))
          (is (= [] writes)))))))

(deftest ^{:stratum 2} a-quarantined-checkout-runs-no-git-for-the-next-request-test
  (testing "a fix session sets core.sshCommand: refused; the next request is refused as quarantined with no git command"
    (with-pr-checkout
      (fn [dir pr-info]
        (let [marker  (str (fs/path (fs/parent dir) "ssh-ran"))
              monitor (state/create-monitor {:repo-slug "acme/app" :self-author "miniforge[bot]"
                                             :worktree-path dir :generate-fn (poisoning-fix dir marker)
                                             :event-bus (events/create-event-bus)})
              gh      (fake-gh (atom []) true)
              route   (fn [id]
                        (with-redefs [github/run-gh-command gh
                                      poller/run-gh gh]
                          (handlers/route-comment monitor pr-info
                                                  (assoc-in change-request [:comment :comment/id] id))))]
          (is (= :fix-git-config-changed (:reason (route 31))))
          (let [[result commands] (git-commands #(route 32))]
            (is (= :fix-quarantined (:reason result)))
            (is (= [] commands)))
          (is (not (fs/exists? marker))))))))
