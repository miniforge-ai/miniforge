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
(ns ai.miniforge.release-executor.push-token-check-test
  "Each host command that would carry the release's token, a push, the
   push's token retry and the ls-remote after a push, checks origin right
   before it runs (`git/origin-token-plan`). An origin a hook repointed
   after `core/step-scope-github-token` gets no token: the command runs
   with GH_TOKEN and GITHUB_TOKEN set empty (`push-auth/withheld-token-env`)."
  (:require
   [ai.miniforge.release-executor.core :as core]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.origin-read :as origin-read]
   [ai.miniforge.release-executor.push-auth :as push-auth]
   [ai.miniforge.release-executor.shell :as shell]
   [babashka.process :as process]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private github
  "origin as the scope step reads it."
  "https://github.com/me/r.git")

(def ^{:stratum 0} ^:private tenant
  "origin after a hook repoints it."
  "https://tenant.ghe.com/me/r.git")

(def ^{:stratum 0} ^:private sha
  "A full commit id."
  (apply str (repeat 40 "a")))

(defn- ^{:stratum 0} git-reply
  "What git prints for ARGV in a worktree whose origin, fetching and
   pushing, is URL, with no pushurl and no other config, and whose branch
   b is at a commit of its own. A push prints nothing and exits
   PUSH-EXIT."
  [argv url push-exit]
  (let [ends? #(= % (take-last (count %) argv))
        ok    #(hash-map :exit 0 :out % :err "")]
    (cond
      (ends? (rest push-auth/origin-target-argv))  (origin-read/host-reply url)
      (some #{"remote.origin.pushurl"} argv)       {:exit 1 :out "" :err ""}
      (ends? ["--get-all" "remote.origin.url"])     (ok (str url "\n"))
      (ends? ["get-url" "--push" "--all" "origin"]) (ok (str url "\n"))
      (ends? ["get-url" "origin"])                  (ok (str url "\n"))
      (ends? ["remote" "-v"])                       (ok (str "origin\t" url " (fetch)\norigin\t" url " (push)\n"))
      (some #{"--show-scope"} argv)                 (ok "")
      (ends? ["config" "--list"])                   (ok (str "remote.origin.url=" url "\n"))
      (some #{"ls-remote"} argv)                    (ok (str (apply str (repeat 40 "b")) "\trefs/heads/b\n"))
      (some #{"push"} argv)                         {:exit push-exit :out "" :err "denied"}
      :else                                         (ok ""))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-origin
  "Run F with git answering for the origin in the atom ORIGIN
   (`git-reply`), each push exiting PUSH-EXIT, and ON-PUSH called with
   each push's argv first. Returns [F's value, the [argv extra-env] of
   each push and ls-remote, in order, the :timeout-ms of each bounded
   `git config --list`]."
  [origin push-exit on-push f]
  (let [calls (atom [])
        lists (atom [])]
    (with-redefs [shell/parent-env  (constantly {})
                  process/shell     (fn [_opts & args] (git-reply (vec args) @origin push-exit))
                  shell/run-bounded (fn [argv opts]
                                      (when (some #{"push" "ls-remote"} argv)
                                        (swap! calls conj [argv (:extra-env opts)]))
                                      (when (= ["config" "--list"] (take-last 2 argv))
                                        (swap! lists conj (:timeout-ms opts)))
                                      (when (some #{"push"} argv) (on-push argv))
                                      (git-reply argv @origin push-exit))]
      [(f) @calls @lists])))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-an-origin-repointed-after-the-scope-step-gets-no-token
  ;; The scope step on a host release whose origin is github.com, then,
  ;; after REPOINT!, a push of each kind and an ls-remote of b with the
  ;; token the scope step kept: [that token, each push's and ls-remote's
  ;; [argv extra-env]].
  (let [scoped-then-run
        (fn [repoint!]
          (let [origin (atom github)]
            (with-origin origin 0 (constantly nil)
              (fn []
                (let [token (:github-token (core/step-scope-github-token
                                            {:host-mode? true :worktree-path "/tmp/wt"
                                             :github-token "tok" :create-pr? true}))]
                  (repoint! origin)
                  (git/push-branch! "/tmp/wt" "b" token)
                  (git/force-push! "/tmp/wt" "b" token)
                  (git/push-commit! "/tmp/wt" sha "b" token [] {:objects (System/getProperty "java.io.tmpdir")} sha)
                  (git/remote-branch-sha! "/tmp/wt" "b" token)
                  token)))))]
    (testing "given the scope step keeps the token for github.com, then a hook repoints origin to another
              host → push-branch!, force-push!, push-commit! and the ls-remote run with GH_TOKEN and
              GITHUB_TOKEN empty"
      (let [[token calls lists] (scoped-then-run #(reset! % tenant))]
        (is (= "tok" token))
        (is (= 4 (count calls)))
        (is (= (repeat 4 git/config-list-timeout-ms) lists)
            "each command's check reads git config under the config-read deadline")
        (is (= 3 (count (filter (fn [[argv]] (and (some #{"push"} argv) (some #{"--recurse-submodules=no"} argv)))
                                calls)))
            "each push leaves submodules alone")
        (doseq [[argv env] calls]
          (is (= "" (get env "GH_TOKEN")) (str argv))
          (is (= "" (get env "GITHUB_TOKEN")) (str argv)))))
    (testing "given a hook repointing origin to a URL whose authority is another host, with github.com after
              its ? and @ → each of them runs with GH_TOKEN and GITHUB_TOKEN empty"
      (let [[_ calls] (scoped-then-run #(reset! % "https://tenant.ghe.com?@github.com/me/r.git"))]
        (is (= 4 (count calls)))
        (doseq [[argv env] calls]
          (is (= "" (get env "GH_TOKEN")) (str argv))
          (is (= "" (get env "GITHUB_TOKEN")) (str argv)))))
    (testing "given origin left on github.com → each of them carries the token"
      (let [[_ calls] (scoped-then-run (constantly nil))]
        (is (= 4 (count calls)))
        (doseq [[argv env] calls]
          (is (= "tok" (get env "GH_TOKEN")) (str argv)))))))

(deftest ^{:stratum 2} test-a-blank-token-is-refused-while-a-withheld-token-s-blank-env-still-pushes
  (testing "given a blank :github-token on a github.com origin → the scope step fails :release/invalid-token, and
            no push runs"
    (let [[state calls] (with-origin (atom github) 0 (constantly nil)
                          #(core/step-scope-github-token {:host-mode? true :worktree-path "/tmp/wt"
                                                          :github-token "" :create-pr? true}))]
      (is (= :release/invalid-token (get-in state [:failure :type])))
      (is (empty? calls))))
  (testing "given a usable token withheld from a push to another host → the push runs, with GH_TOKEN and
            GITHUB_TOKEN set empty"
    (let [[r calls] (with-origin (atom tenant) 0 (constantly nil) #(git/push-branch! "/tmp/wt" "b" "tok"))]
      (is (:success? r))
      (is (= 1 (count calls)))
      (is (= {"GH_TOKEN" "" "GITHUB_TOKEN" ""} (select-keys (second (first calls)) ["GH_TOKEN" "GITHUB_TOKEN"]))))))

(deftest ^{:stratum 2} test-the-push-s-token-retry-checks-origin-again-right-before-it
  (testing "given a push that fails, during which origin is repointed to another host → no retry,
            so the token goes nowhere, and the reason is the other host"
    (let [origin    (atom github)
          [r calls] (with-origin origin 1 (fn [_] (reset! origin tenant))
                      #(git/push-branch! "/tmp/wt" "b" "tok"))]
      (is (= 1 (count calls)))
      (is (= "tok" (get-in calls [0 1 "GH_TOKEN"])) "the first push was checked against github.com")
      (is (= :push/token-retry-untrusted-host (:token-retry-skipped r)))))
  (testing "given a push that fails with origin left on github.com → one retry, carrying the token"
    (let [origin    (atom github)
          [_ calls] (with-origin origin 1 (constantly nil) #(git/push-branch! "/tmp/wt" "b" "tok"))]
      (is (= 2 (count calls)))
      (is (= "tok" (get-in calls [1 1 "GH_TOKEN"])))
      (is (some? (get-in calls [1 1 "GIT_CONFIG_COUNT"]))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.release-executor.push-token-check-test))
