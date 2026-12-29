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
(ns ai.miniforge.release-executor.push-target-host-test
  "On the host, a push to origin, its token retry, and the ls-remote that
   stands in for a push run only after the reads of where the push goes
   allow them (`push-auth/push-target-refusal`), with or without a token.
   git's replies are stubbed at `shell/run-bounded`."
  (:require
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.push-auth :as push-auth]
   [ai.miniforge.release-executor.shell :as shell]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} url
  "origin's URL in these tests."
  "git@github.com:o/r.git")

(def ^{:stratum 0} refusals
  "Each case that refuses, with the refusal it gives."
  {:group :origin-group :unconfigured :origin-unconfigured :stopped :origin-config-unread
   :percent :origin-percent-encoded})

(def ^{:stratum 0} commands
  "Each host command checked, as [label (fn [token] result) the argv word
   that marks it]."
  [["push-branch!" #(git/push-branch! "/tmp/wt" "feat/x" %) "push"]
   ["force-push!" #(git/force-push! "/tmp/wt" "feat/x" %) "push"]
   ["remote-branch-sha!" #(git/remote-branch-sha! "/tmp/wt" "feat/x" %) "ls-remote"]])

(deftest ^{:stratum 0} test-remote-branch-sha-gives-the-refusal-before-comparing-urls
  (doseq [[given reply expected reads]
          [["no remote named origin"
            {push-auth/origin-target-argv        {:exit 1 :out "" :err ""}
             ["git" "remote" "get-url" "origin"] {:exit 2 :out "" :err "error: No such remote 'origin'"}}
            :origin-unconfigured [push-auth/origin-target-argv]]
           ["a push URL with a % that differs from the fetch URL"
            {push-auth/origin-target-argv        {:exit 0 :out "remote.origin.url https://github.com/o/r.git\n" :err ""}
             ["git" "remote" "get-url" "origin"] {:exit 0 :out "https://github.com/o/r.git\n" :err ""}
             push-auth/push-url-argv             {:exit 0 :out "https://github.com/o/r%41.git\n" :err ""}}
            :origin-percent-encoded [push-auth/origin-target-argv push-auth/push-url-argv]]]]
    (testing (str "given " given " → refused as " expected " after only the check's reads")
      (let [ran (atom [])
            r   (with-redefs [shell/parent-env  (constantly {})
                              shell/run-bounded (fn [args _opts]
                                                  (swap! ran conj (vec args))
                                                  (get reply (vec args) {:exit 2 :out "" :err "unexpected"}))]
                  (git/remote-branch-sha! "/tmp/wt" "feat/x" "ghp_test"))]
        (is (= expected (:refusal r)))
        (is (= reads @ran))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} push-with-keys
  "[result pushes] of push-branch! with a token, the read of the keys
   answering each of KEYS in turn, and each push exiting PUSH-EXIT."
  [keys push-exit]
  (let [pushes (atom 0)
        left   (atom keys)
        r      (with-redefs [shell/parent-env  (constantly {})
                             shell/run-bounded (fn [args _opts]
                                                 (cond
                                                   (= push-auth/origin-target-argv (vec args))
                                                   (let [[k & more] @left] (when more (reset! left more)) k)
                                                   (some #{"push"} args) (do (swap! pushes inc) {:exit push-exit :out "" :err "denied"})
                                                   (= "remote.origin.pushurl" (last args)) {:exit 1 :out "" :err ""}
                                                   :else {:exit 0 :out url :err ""}))]
                 (git/push-branch! "/tmp/wt" "feat/x" "ghp_test"))]
    [r @pushes]))

(def ^{:stratum 1} replies
  "The stubbed replies to the reads of where the push goes, by case."
  {:allowed      {push-auth/origin-target-argv {:exit 0 :out (str "remote.origin.url " url "\n") :err ""}
                  push-auth/push-url-argv      {:exit 0 :out (str url "\n") :err ""}}
   :group        {push-auth/origin-target-argv {:exit 0 :out (str "remotes.origin other\nremote.origin.url " url "\n") :err ""}}
   :unconfigured {push-auth/origin-target-argv {:exit 1 :out "" :err ""}}
   :stopped      {push-auth/origin-target-argv {:exit 124 :out "" :err "" :timed-out? true}}
   :percent      {push-auth/origin-target-argv            {:exit 0 :out "remote.origin.url https://github.com/o/r%41.git\n" :err ""}
                  ["git" "remote" "get-url" "origin"]     {:exit 0 :out "https://github.com/o/r%41.git\n" :err ""}
                  push-auth/push-url-argv                 {:exit 0 :out "https://github.com/o/r%41.git\n" :err ""}}})

(deftest ^{:stratum 1} test-an-interrupted-read-refuses-the-command-and-keeps-the-interrupt
  (doseq [[label call word] commands]
    (testing (str label ": given the read of the keys interrupted → refused as :origin-config-unread, the command
                  does not run, and the interrupt stays pending")
      (let [ran      (atom [])
            r        (with-redefs [shell/parent-env  (constantly {})
                                   shell/run-bounded (fn [args _opts]
                                                       (swap! ran conj (vec args))
                                                       (if (= push-auth/origin-target-argv (vec args))
                                                         (do (.interrupt (Thread/currentThread))
                                                             {:exit 130 :out "" :err "" :interrupted? true})
                                                         {:exit 0 :out url :err ""}))]
                       (call "ghp_test"))
            ;; Read and clear the flag before any `is`: clojure.test's `is`
            ;; would clear a pending interrupt itself.
            pending? (Thread/interrupted)]
        (is (= :origin-config-unread (:refusal r)))
        (is (:interrupted? r) "the refusal keeps the read's :interrupted?")
        (is (not-any? #(some #{word} %) @ran))
        (is pending?)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-host-command-refused-by-the-reads-does-not-run
  (doseq [[label call word] commands
          [case expected]   refusals
          token             [nil "ghp_test"]]
    (testing (str label ", token " (if token "set" "unset") ": given " (name case) " → refused as " expected
                  ", and the command does not run")
      (let [ran (atom [])
            r   (with-redefs [shell/parent-env  (constantly {})
                              shell/run-bounded (fn [args _opts]
                                                  (swap! ran conj (vec args))
                                                  (get-in replies [case (vec args)] {:exit 0 :out url :err ""}))]
                  (call token))]
        (is (not (:success? r)))
        (is (= expected (:refusal r)))
        (is (= (when (= :stopped case) {:timed-out? true})
               (not-empty (select-keys r [:timed-out? :interrupted? :anomaly])))
            "only a refusal on a stopped read carries its stop flag")
        (is (not-any? #(some #{word} %) @ran))))))

(deftest ^{:stratum 2} test-a-host-command-the-reads-allow-runs
  (doseq [[label call word] commands
          token             [nil "ghp_test"]]
    (testing (str label ", token " (if token "set" "unset") ": given a URL, no group and a plain push URL → the command
                  runs after the read of the keys and one read of the push URLs")
      (let [ran (atom [])]
        (with-redefs [shell/parent-env  (constantly {})
                      shell/run-bounded (fn [args _opts]
                                          (swap! ran conj (vec args))
                                          (get-in replies [:allowed (vec args)] {:exit 0 :out url :err ""}))]
          (call token))
        (let [ran     @ran
              read-at (.indexOf ran push-auth/origin-target-argv)
              urls-at (.indexOf ran push-auth/push-url-argv)
              run-at  (first (keep-indexed (fn [i argv] (when (some #{word} argv) i)) ran))]
          (is (< -1 read-at (or run-at -1)) "the command runs, after the read of the keys")
          (is (< -1 urls-at (or run-at -1)) "and after the read of the push URLs")
          (is (= 1 (count (filter #{push-auth/push-url-argv} ran)))
              "the refusal and the token plan share one read of the push URLs"))))))

(deftest ^{:stratum 2} test-the-token-retry-runs-only-after-the-reads-allow-it-again
  (testing "given a push that fails, then a group set before the retry → the retry is refused, and only the first push ran"
    (let [[r pushes] (push-with-keys (map #(get-in replies [% push-auth/origin-target-argv]) [:allowed :group]) 1)]
      (is (= 1 pushes))
      (is (= :origin-group (:refusal r)))))
  (testing "given a group that refuses the first check, then removed → the refusal is the result, and nothing is pushed"
    (let [[r pushes] (push-with-keys (map #(get-in replies [% push-auth/origin-target-argv]) [:group :allowed]) 0)]
      (is (zero? pushes))
      (is (= :origin-group (:refusal r))))))

(deftest ^{:stratum 2} test-the-reads-carry-the-command-s-git-args
  (testing "given remote-branch-sha! with git-args -c a.b=c → each read of origin's config runs as git -c a.b=c,
            as the ls-remote does"
    (let [ran (atom [])]
      (with-redefs [shell/parent-env  (constantly {})
                    shell/run-bounded (fn [args _opts]
                                        (swap! ran conj (vec args))
                                        (let [tail (vec (drop 3 args))]
                                          (get-in replies [:allowed (into ["git"] tail)] {:exit 0 :out url :err ""})))]
        (git/remote-branch-sha! "/tmp/wt" "feat/x" "ghp_test" ["-c" "a.b=c"]))
      (is (seq @ran))
      (doseq [argv @ran]
        (is (= ["git" "-c" "a.b=c"] (take 3 argv)) (str argv))))))
