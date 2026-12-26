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
(ns ci-stable-tag-test
  "Main CI tags each commit whose run passed every job, so a pull request
   tests only what changed since. The tag must fall inside poly's stable
   pattern, be unique to its commit, and not be written twice."
  (:require
   [ai.miniforge.bb-test-runner.interface :as bb-test-runner]
   [babashka.process :as p]
   [ci-stable-tag :as sut]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [release]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} sha "785ebd15b79fd93688a13b215f8b11beaf99e17b")

(def ^{:stratum 0} day (java.time.LocalDate/of 2026 12 11))

(def ^{:stratum 0} other-tags
  "`git ls-remote --tags` lines for tags that do not make the commit
   785ebd15b stable: an annotated and a lightweight stable tag on other
   commits, and on 785ebd15b itself a release tag and an old `stable/`
   tag, which poly does not read as stable."
  (str "954e10b0f37d24c383ac7ff086ab1e548009309d\trefs/tags/stable-20261211\n"
       "1111111111111111111111111111111111111111\trefs/tags/stable-20261211^{}\n"
       "2222222222222222222222222222222222222222\trefs/tags/stable-20260516\n"
       "785ebd15b79fd93688a13b215f8b11beaf99e17b\trefs/tags/stable/2026-05-26-policy-enforcement\n"
       "3333333333333333333333333333333333333333\trefs/tags/v2026.12.11.1\n"
       "785ebd15b79fd93688a13b215f8b11beaf99e17b\trefs/tags/v2026.12.11.1^{}\n"))

(def ^{:stratum 0} annotated-on-sha
  "`git ls-remote --tags` lines for an annotated stable tag on 785ebd15b."
  (str "4444444444444444444444444444444444444444\trefs/tags/stable-ci-20261210-785ebd15b79f\n"
       "785ebd15b79fd93688a13b215f8b11beaf99e17b\trefs/tags/stable-ci-20261210-785ebd15b79f^{}\n"))

(def ^{:stratum 0} lightweight-on-sha
  "A `git ls-remote --tags` line for a lightweight stable tag on 785ebd15b."
  "785ebd15b79fd93688a13b215f8b11beaf99e17b\trefs/tags/stable-lisa\n")

(defn ^{:stratum 0} workspace-stable-pattern
  "The `:stable` tag pattern poly reads from workspace.edn."
  []
  (-> (slurp "workspace.edn") edn/read-string :tag-patterns :stable))

(deftest ^{:stratum 0} failed-stable-check-test
  (let [ran (atom [])
        failing (fn [task]
                  (reset! ran [])
                  (with-redefs [p/sh (fn [_ _ t] (swap! ran conj t) {:exit (if (= task t) 1 0)})]
                    (release/failed-stable-check)))]
    (testing "given every check passes → nil, after poly check, compile and the full suite all ran"
      (is (nil? (failing nil)))
      (is (= ["poly:check" "compile" "test:all"] @ran)))
    (testing "given one fails → that check, and later ones do not run"
      (is (= "poly:check" (failing "poly:check")))
      (is (= ["poly:check"] @ran))
      (is (= "compile" (failing "compile")))
      (is (= ["poly:check" "compile"] @ran))
      (is (= "test:all" (failing "test:all"))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} tag-name-test
  (testing "given a date and a commit → the prefix, YYYYMMDD and the first twelve digits"
    (is (= "stable-ci-20261211-785ebd15b79f" (sut/tag-name day sha))))
  (testing "given the name → poly's stable pattern and bb test's stable globs both accept it"
    (let [tag (sut/tag-name day sha)]
      (is (re-find (re-pattern (workspace-stable-pattern)) tag))
      (is (bb-test-runner/stable-tags-present? [tag]))))
  (testing "given a branch or an old tag with stable elsewhere in its name → poly's pattern does not match it"
    (doseq [other ["github/ci/auto-stable-tag" "stable/main-2026-02-27" "unstable-20261211"]]
      (is (nil? (re-find (re-pattern (workspace-stable-pattern)) other)) other)))
  (testing "given the name → it is not the stable-YYYYMMDD tag that cut! deletes and re-creates"
    (is (not (re-matches #"stable-\d{8}" (sut/tag-name day sha))))))

(deftest ^{:stratum 1} tagged-objects-test
  (testing "given ls-remote lines → the objects stable tags point at, peeled commits included, release tags left out"
    (is (= #{"954e10b0f37d24c383ac7ff086ab1e548009309d"
             "1111111111111111111111111111111111111111"
             "2222222222222222222222222222222222222222"}
           (sut/tagged-objects other-tags))))
  (testing "given empty or missing output → no objects"
    (is (= #{} (sut/tagged-objects "")))
    (is (= #{} (sut/tagged-objects nil)))))

(deftest ^{:stratum 1} plan-test
  (testing "given a commit no stable tag points at → its tag, with the run in the message"
    (is (= {:tag "stable-ci-20261211-785ebd15b79f"
            :message "Stable: ci.yml run 48723571381 passed every job on main"}
           (sut/plan day sha "48723571381" other-tags))))
  (testing "given an annotated or a lightweight stable tag already on the commit → skip"
    (is (contains? (sut/plan day sha "1" (str other-tags annotated-on-sha)) :skip))
    (is (contains? (sut/plan day sha "1" (str other-tags lightweight-on-sha)) :skip)))
  (testing "given a missing, short or upper-case commit id → error"
    (doseq [bad [nil "" "785ebd15b" (str/upper-case sha)]]
      (is (contains? (sut/plan day bad "1" other-tags) :error) (pr-str bad)))))

(deftest ^{:stratum 1} tag-ci-commit!-test
  (let [calls (atom [])
        tag! (fn [listed]
               (reset! calls [])
               (with-redefs [release/sh (fn [& _] listed)
                             p/shell (fn [& args] (swap! calls conj (vec args)))]
                 (let [plan (atom nil)]
                   (with-out-str (reset! plan (release/tag-ci-commit! sha "7")))
                   @plan)))]
    (testing "given origin's tags cannot be listed → error, and nothing is tagged or pushed"
      (is (contains? (tag! nil) :error))
      (is (= [] @calls)))
    (testing "given a stable tag already on the commit → skip, and nothing is tagged or pushed"
      (is (contains? (tag! (str other-tags annotated-on-sha)) :skip))
      (is (= [] @calls)))
    (testing "given an untagged commit → an annotated tag by the Actions bot, then a push of that tag only"
      (let [{:keys [tag]} (tag! other-tags)]
        (is (str/starts-with? tag sut/prefix))
        (is (str/ends-with? tag "-785ebd15b79f"))
        (is (= [["git" "-c" "user.name=github-actions[bot]"
                 "-c" "user.email=41898282+github-actions[bot]@users.noreply.github.com"
                 "tag" "-a" tag sha "-m" "Stable: ci.yml run 7 passed every job on main"]
                ["git" "push" "origin" (str "refs/tags/" tag)]]
               @calls))))))
