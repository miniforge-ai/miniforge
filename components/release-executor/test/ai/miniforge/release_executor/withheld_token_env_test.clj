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
(ns ai.miniforge.release-executor.withheld-token-env-test
  "Once the scope step withholds the release's token, every host gh and
   git call after it runs with GH_TOKEN and GITHUB_TOKEN blank
   (`core/host-token`, `push-auth/host-token-env`), so gh uses its stored
   login for the host. A github.com release with no token of its own
   leaves the process environment as it is."
  (:require
   [ai.miniforge.release-executor.core :as core]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.origin-read :as origin-read]
   [ai.miniforge.release-executor.push-auth :as push-auth]
   [ai.miniforge.release-executor.shell :as shell]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} network?
  "True for ARGV, a gh call or a git fetch, push or ls-remote."
  [argv]
  (or (= "gh" (first argv)) (some #{"fetch" "push" "ls-remote"} argv)))

(def ^{:stratum 0} ^:private calls
  "Each host call kind, as [kind (fn [token] result)]: gh, the two
   fetches, the pushes and the ls-remote."
  [["gh auth status" #(git/check-gh-auth! % "github.com")]
   ["gh pr list" #(git/find-pr! "/tmp/wt" "b" "main" % "github.com/o/r")]
   ["gh pr view" #(git/pr-base! "/tmp/wt" "https://github.com/o/r/pull/1" % "github.com/o/r")]
   ["gh pr create" #(git/create-pr! "/tmp/wt" {:title "t" :body "b" :base-branch "main" :head-branch "b"
                                               :repository "github.com/o/r"} %)]
   ["gh pr edit" #(git/edit-pr-body! "/tmp/wt" 1 "body" % "github.com/o/r")]
   ["git fetch (create-branch!)" #(git/create-branch! "/tmp/wt" "b" %)]
   ["git fetch (fetch-branch!)" #(git/fetch-branch! "/tmp/wt" "base" %)]
   ["git push (push-branch!)" #(git/push-branch! "/tmp/wt" "b" %)]
   ["git push (force-push!)" #(git/force-push! "/tmp/wt" "b" %)]
   ["git ls-remote" #(git/remote-branch-sha! "/tmp/wt" "b" %)]])

(defn- ^{:stratum 0} reply
  "What git or gh prints for ARGV: origin at https://github.com/o/r.git, with no remote group, a PR at
   #1, and PUSH-EXIT for a push."
  [argv push-exit]
  (cond
    (= (rest push-auth/origin-target-argv) (take-last (dec (count push-auth/origin-target-argv)) argv))
    (origin-read/host-reply "https://github.com/o/r.git")

    (some #{"push"} argv)          {:exit push-exit :out "" :err "denied"}
    (some #{"get-url" "-v"} argv)  {:exit 0 :out "https://github.com/o/r.git\n" :err ""}
    (= "gh" (first argv))          {:exit 0 :out "https://github.com/o/r/pull/1\n" :err ""}
    :else                          {:exit 0 :out "" :err ""}))

(deftest ^{:stratum 0} test-the-scope-step-marks-a-withheld-token-for-the-host-calls
  (doseq [[given origin remotes token withheld?]
          [["an origin on another host" "https://tenant.ghe.com/o/r.git" nil "ghp_x" true]
           ["an origin on another host, and no token" "https://tenant.ghe.com/o/r.git" nil nil true]
           ["a second remote on another host" "https://github.com/o/r.git" (str "origin\thttps://github.com/o/r.git (fetch)\norigin\thttps://github.com/o/r.git (push)\n"
                                                                                "fork\thttps://tenant.ghe.com/o/r.git (fetch)\n")
            "ghp_x" true]
           ["a github.com release with no token of its own" "https://github.com/o/r.git" nil nil false]
           ["a github.com release with its token" "https://github.com/o/r.git" nil "ghp_x" false]]]
    (testing (str "given " given " → " (if withheld? "the host calls get push-auth/withheld" "no mark"))
      (let [listing (or remotes (str "origin\thttps://github.com/o/r.git (fetch)\norigin\thttps://github.com/o/r.git (push)\n"))
            state   (with-redefs [git/bounded-exec! (fn [_ argv _]
                                                      {:success? true
                                                       :output   (if (= ["git" "remote" "-v"] argv) listing origin)})]
                      (core/step-scope-github-token {:host-mode? true :worktree-path "/tmp/wt" :create-pr? true
                                                     :github-token token}))]
        (is (not (core/failed? state)) (str (:failure state)))
        (is (nil? (:github-token (when withheld? state))))
        (is (= (if withheld? push-auth/withheld token) (core/host-token state)))))))

(defn- ^{:stratum 0} scoped
  "The state the scope step leaves for a host release with no token,
   opening a PR when CREATE-PR?, whose reads of origin's URL and of
   `git remote -v` give URL-R and LIST-R."
  [create-pr? url-r list-r]
  (with-redefs [git/bounded-exec! (fn [_ argv _] (if (= ["git" "remote" "-v"] argv) list-r url-r))]
    (core/step-scope-github-token {:host-mode? true :worktree-path "/tmp/wt" :create-pr? create-pr?})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} network-envs
  "The :extra-env of each gh, fetch, push and ls-remote call that CALL!
   makes with TOKEN, each push exiting PUSH-EXIT, as [argv env]."
  [call! token push-exit]
  (let [seen (atom [])]
    (with-redefs [shell/parent-env               (constantly {})
                  fs/which                       (constantly "/usr/bin/gh")
                  shell/shell-unless-interrupted (fn [_opts & args] (reply (vec args) push-exit))
                  shell/run-bounded              (fn [argv opts]
                                                   (when (network? argv) (swap! seen conj [(vec argv) (:extra-env opts)]))
                                                   (reply argv push-exit))]
      (call! token))
    @seen))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-every-host-call-runs-with-blank-tokens-once-the-token-is-withheld
  (doseq [[kind call!] calls]
    (testing (str kind ": given the token withheld → each of its gh and git network calls runs with GH_TOKEN and
                  GITHUB_TOKEN blank")
      (let [envs (network-envs call! push-auth/withheld 0)]
        (is (seq envs))
        (doseq [[argv env] envs]
          (is (= "" (get env "GH_TOKEN")) (str argv))
          (is (= "" (get env "GITHUB_TOKEN")) (str argv)))))))

(deftest ^{:stratum 2} test-a-withheld-token-gets-no-retry
  (doseq [[kind call!] (filter #(re-find #"git push" (first %)) calls)]
    (testing (str kind ": given the token withheld and a push that fails → one push, with blank tokens, and no retry")
      (let [envs (network-envs call! push-auth/withheld 1)]
        (is (= 1 (count (filter #(some #{"push"} (first %)) envs))))
        (is (= "" (get-in (first envs) [1 "GH_TOKEN"])))))))

(deftest ^{:stratum 2} test-no-token-of-the-release-s-own-leaves-the-environment-as-it-is
  (doseq [[kind call!] calls]
    (testing (str kind ": given no token and nothing withheld → no call sets GH_TOKEN or GITHUB_TOKEN")
      (doseq [[argv env] (network-envs call! nil 0)]
        (is (not (contains? env "GH_TOKEN")) (str argv))
        (is (not (contains? env "GITHUB_TOKEN")) (str argv))))))

(deftest ^{:stratum 2} test-the-release-s-push-step-passes-the-withheld-mark
  (testing "given a host release whose scope step withheld the token → step-push's push runs with GH_TOKEN and
            GITHUB_TOKEN blank"
    (let [envs (network-envs (fn [_] (core/step-push (core/withhold {:host-mode? true :create-pr? true
                                                                     :worktree-path "/tmp/wt" :branch "b"
                                                                     :github-token "ghp_x"})))
                             nil 0)]
      (is (= 1 (count envs)))
      (doseq [[argv env] envs]
        (is (= "" (get env "GH_TOKEN")) (str argv))
        (is (= "" (get env "GITHUB_TOKEN")) (str argv))))))

(deftest ^{:stratum 2} test-a-host-release-with-no-token-is-marked-unless-origin-and-every-remote-are-on-github-com
  (doseq [[given create-pr? url-r list-r marked?]
          [["no PR and a ghe.com origin" false {:success? true :output "https://tenant.ghe.com/o/r.git"} nil true]
           ["no PR, a github.com origin and a second remote on another host" false
            {:success? true :output "https://github.com/o/r.git"}
            {:success? true :output (str "origin\thttps://github.com/o/r.git (fetch)\n"
                                         "fork\thttps://tenant.ghe.com/o/r.git (fetch)\n")}
            true]
           ["a PR, a github.com origin and a second remote on another host" true
            {:success? true :output "https://github.com/o/r.git"}
            {:success? true :output (str "origin\thttps://github.com/o/r.git (fetch)\n"
                                         "fork\thttps://tenant.ghe.com/o/r.git (fetch)\n")}
            true]
           ["no PR, origin and every remote on github.com" false
            {:success? true :output "https://github.com/o/r.git"}
            {:success? true :output "origin\thttps://github.com/o/r.git (fetch)\n"}
            false]
           ["a PR, origin and every remote on github.com" true
            {:success? true :output "https://github.com/o/r.git"}
            {:success? true :output "origin\thttps://github.com/o/r.git (fetch)\n"}
            false]
           ["no PR and a read of origin's URL interrupted" false
            {:success? false :output "" :error "interrupted" :interrupted? true} nil true]
           ["no PR and a read of the remotes stopped at its deadline" false
            {:success? true :output "https://github.com/o/r.git"}
            {:success? false :output "" :error "timed out" :timed-out? true}
            true]
           ["a PR and a read of the remotes stopped at its deadline" true
            {:success? true :output "https://github.com/o/r.git"}
            {:success? false :output "" :error "timed out" :timed-out? true}
            true]]]
    (testing (str "given " given " → " (if marked? "marked, the release goes on, and both fetches run with
                  GH_TOKEN and GITHUB_TOKEN blank" "unmarked, and both fetches leave the ambient variables as they are"))
      (let [state (scoped create-pr? url-r list-r)
            token (core/host-token state)]
        (is (not (core/failed? state)) (str (:failure state)))
        (is (= (when marked? push-auth/withheld) token))
        (doseq [call! [#(git/create-branch! "/tmp/wt" "b" %) #(git/fetch-branch! "/tmp/wt" "base" %)]
                :let  [envs (network-envs call! token 0)]]
          (is (seq envs))
          (doseq [[argv env] envs]
            (if marked?
              (is (= ["" ""] [(get env "GH_TOKEN") (get env "GITHUB_TOKEN")]) (str argv))
              (is (not-any? #(contains? env %) ["GH_TOKEN" "GITHUB_TOKEN"]) (str argv)))))))))
