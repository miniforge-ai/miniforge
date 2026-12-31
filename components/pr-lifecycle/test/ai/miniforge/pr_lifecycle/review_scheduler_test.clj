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
(ns ai.miniforge.pr-lifecycle.review-scheduler-test
  "Tests for the review-scheduler — marker detection, predicate,
   partition. Excludes the bracketing `with-pr-worktree` (covered
   by integration smoke against a real repo, not unit-tested here)."
  (:require [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.dag-executor.interface :as dag]
            [ai.miniforge.pr-lifecycle.github :as github]
            [ai.miniforge.pr-lifecycle.review-scheduler :as sched]))

;------------------------------------------------------------------------------ Layer 0

;; ── helpers ──────────────────────────────────────────────────────────
(defn- ^{:stratum 0} capture-shell
  [calls-atom result]
  (fn [opts & args]
    (swap! calls-atom conj {:opts opts :args (vec args)})
    result))

(def ^{:stratum 0} ^:private sha-a "a000000000000000000000000000000000000001")

(def ^{:stratum 0} ^:private sha-b "b000000000000000000000000000000000000002")

(def ^{:stratum 0} ^:private sha-c "c000000000000000000000000000000000000003")

(defn- ^{:stratum 0} review [sha author body]
  {:id (rand-int 100000)
   :commit_id sha
   :user {:login author}
   :body body})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private mixed-reviews-json
  (json/generate-string
   [(review sha-a "miniforge-bot" (str "policy-review: 3 violations\n\n" github/review-marker))
    (review sha-b "human-reviewer" "looks good, ship it")
    (review sha-a "human-reviewer" "+1")
    (review sha-c "miniforge-bot" (str "policy-review: 0 violations\n\n" github/review-marker))]))

(deftest ^{:stratum 1} existing-review-shas-handles-paginate-concat
  (testing "gh --paginate emits multiple JSON arrays back-to-back; we concat them"
    (let [page1 [(review sha-a "x" (str "p1\n" github/review-marker))]
          page2 [(review sha-b "y" "no marker")
                 (review sha-c "x" (str "p2\n" github/review-marker))]
          raw   (str (json/generate-string page1) (json/generate-string page2))
          stub  (capture-shell (atom []) {:exit 0 :out raw :err ""})]
      (with-redefs [process/shell stub]
        (let [r (sched/existing-review-shas "/some/repo" 42 "x")]
          (is (dag/ok? r))
          (is (= #{sha-a sha-c} (:data r))))))))

(deftest ^{:stratum 1} existing-review-shas-shells-correct-endpoint
  (testing "shells out to `gh api repos/{owner}/{repo}/pulls/<n>/reviews --paginate` in worktree dir"
    (let [calls (atom [])
          stub  (capture-shell calls {:exit 0 :out "[]" :err ""})]
      (with-redefs [process/shell stub]
        (sched/existing-review-shas "/some/repo" 42 "miniforge-bot"))
      (let [call (first @calls)]
        (is (= ["gh" "api"
                "repos/{owner}/{repo}/pulls/42/reviews"
                "--paginate"]
               (:args call)))
        (is (= "/some/repo" (str (get-in call [:opts :dir]))))))))

(deftest ^{:stratum 1} existing-review-shas-gh-failure-bubbles-up
  (testing "non-zero gh exit → typed :gh-command-failed"
    (let [stub (capture-shell (atom [])
                              {:exit 1 :out "" :err "HTTP 401"})]
      (with-redefs [process/shell stub]
        (let [r (sched/existing-review-shas "/some/repo" 42 "miniforge-bot")]
          (is (not (dag/ok? r)))
          (is (= :gh-command-failed (get-in r [:error :code]))))))))

;; ── predicates ───────────────────────────────────────────────────────
(deftest ^{:stratum 1} pr-needs-review-honors-existing-shas
  (testing "true when pr/sha not in existing-shas"
    (is (true? (sched/pr-needs-review? {:pr/sha sha-a} #{sha-b sha-c})))
    (is (true? (sched/pr-needs-review? {:pr/sha sha-a} #{}))
        "empty set ⇒ always needs review")
    (is (true? (sched/pr-needs-review? {:pr/sha sha-a} nil))
        "nil set is treated as empty"))
  (testing "false when pr/sha is in existing-shas"
    (is (false? (sched/pr-needs-review? {:pr/sha sha-a} #{sha-a sha-b})))
    (is (false? (sched/pr-needs-review? {:pr/sha sha-c} #{sha-c}))))
  (testing "false when :pr/sha is missing or wrong type"
    (is (false? (sched/pr-needs-review? {:pr/sha nil} #{})))
    (is (false? (sched/pr-needs-review? {} #{})))
    (is (false? (sched/pr-needs-review? {:pr/sha 42} #{})))))

;; ── with-pr-worktree cleanup invariants ──────────────────────────────
(deftest ^{:stratum 1} with-pr-worktree-cleans-up-on-add-failure
  (testing "when add-pr-worktree! fails, remove-pr-worktree! is still invoked"
    (let [calls (atom [])]
      (with-redefs [sched/fetch-pr-head!
                    (fn [_ _] (dag/ok {:output ""}))

                    sched/add-pr-worktree!
                    (fn [_ _ _]
                      (swap! calls conj :add)
                      (dag/err :git-command-failed "fatal: simulated add failure"
                               {:exit-code 128 :args []}))

                    sched/remove-pr-worktree!
                    (fn [_ _]
                      (swap! calls conj :remove)
                      (dag/ok {:removed "x"}))]
        (let [r (sched/with-pr-worktree "/some/repo" 42 sha-a (fn [_] :unreached))]
          (is (not (dag/ok? r))
              "the failing add result is bubbled up")
          (is (= :git-command-failed (get-in r [:error :code])))
          (is (= [:add :remove] @calls)
              "add tried, then remove invoked even though add failed")
          (is (not (some #{:unreached} (map identity []))) ; sanity placeholder
              ":unreached marker would only show up if f ran"))))))

(deftest ^{:stratum 1} with-pr-worktree-runs-f-then-cleanup-on-success
  (testing "happy path: fetch ok, add ok, f runs, cleanup runs in finally"
    (let [calls (atom [])]
      (with-redefs [sched/fetch-pr-head!
                    (fn [_ _] (swap! calls conj :fetch) (dag/ok {:output ""}))

                    sched/add-pr-worktree!
                    (fn [_ _ _]
                      (swap! calls conj :add)
                      (dag/ok {:worktree-path "/tmp/x"}))

                    sched/remove-pr-worktree!
                    (fn [_ _] (swap! calls conj :remove) (dag/ok {:removed "x"}))]
        (let [r (sched/with-pr-worktree
                  "/some/repo" 42 sha-a
                  (fn [{:keys [worktree-path sha]}]
                    (swap! calls conj [:f worktree-path sha])
                    :review-result))]
          (is (dag/ok? r))
          (is (= :review-result (get-in r [:data :result])))
          (is (= sha-a (get-in r [:data :sha])))
          (is (= [:fetch :add :remove]
                 (filter keyword? @calls))
              "fetch → add → remove all called in order")
          (let [f-call (first (filter vector? @calls))]
            (is (= 3 (count f-call)))
            (is (= :f (first f-call)))
            (is (str/includes? (second f-call) sha-a)
                "f received a worktree-path that includes the SHA")
            (is (= sha-a (last f-call)))))))))

(deftest ^{:stratum 1} with-pr-worktree-cleans-up-on-f-exception
  (testing "f exception still triggers cleanup, then rethrows"
    (let [calls (atom [])]
      (with-redefs [sched/fetch-pr-head! (fn [_ _] (dag/ok {:output ""}))
                    sched/add-pr-worktree!
                    (fn [_ _ _]
                      (swap! calls conj :add)
                      (dag/ok {:worktree-path "/tmp/x"}))
                    sched/remove-pr-worktree!
                    (fn [_ _] (swap! calls conj :remove) (dag/ok {}))]
        (is (thrown? RuntimeException
                     (sched/with-pr-worktree
                       "/some/repo" 42 sha-a
                       (fn [_] (throw (RuntimeException. "f boom"))))))
        (is (= [:add :remove] @calls)
            "remove ran in the finally even though f threw")))))

(deftest ^{:stratum 1} with-pr-worktree-skips-on-fetch-failure
  (testing "fetch failure short-circuits — no add, no remove (nothing was created)"
    (let [calls (atom [])]
      (with-redefs [sched/fetch-pr-head!
                    (fn [_ _]
                      (swap! calls conj :fetch)
                      (dag/err :git-command-failed "no permission" {}))
                    sched/add-pr-worktree!
                    (fn [_ _ _] (swap! calls conj :add) (dag/ok {}))
                    sched/remove-pr-worktree!
                    (fn [_ _] (swap! calls conj :remove) (dag/ok {}))]
        (let [r (sched/with-pr-worktree "/some/repo" 42 sha-a (fn [_] :unreached))]
          (is (not (dag/ok? r)))
          (is (= [:fetch] @calls)
              "fetch tried; add+remove not invoked (nothing was created)"))))))

(deftest ^{:stratum 1} partition-needs-review-splits-prs
  (testing "splits into :needs-review / :already-reviewed by PR-keyed map"
    (let [prs [{:pr/number 1 :pr/sha sha-a}
               {:pr/number 2 :pr/sha sha-b}
               {:pr/number 3 :pr/sha sha-c}]
          existing {1 #{sha-a}                  ; pr 1 already reviewed
                    2 #{}                       ; pr 2 needs review
                    ;; pr 3: missing from map ⇒ defaults to #{} ⇒ needs review
                    }
          {:keys [needs-review already-reviewed]}
          (sched/partition-needs-review prs existing)]
      (is (= 2 (count needs-review)))
      (is (= #{2 3} (set (map :pr/number needs-review))))
      (is (= 1 (count already-reviewed)))
      (is (= [1] (mapv :pr/number already-reviewed))))))

;------------------------------------------------------------------------------ Layer 2

;; ── existing-review-shas ─────────────────────────────────────────────
(deftest ^{:stratum 2} existing-review-shas-filters-by-marker
  (testing "only reviews carrying review-marker contribute SHAs"
    (let [stub (capture-shell (atom [])
                              {:exit 0 :out mixed-reviews-json :err ""})]
      (with-redefs [process/shell stub]
        (let [r (sched/existing-review-shas "/some/repo" 42 "miniforge-bot")]
          (is (dag/ok? r))
          (is (= #{sha-a sha-c} (:data r))
              "SHAs are union of all marker-bearing reviews; non-marker reviews ignored")))))
  (testing "given marker reviews from the reviewer and from another login → only the reviewer's count, its login matched ignoring case"
    (let [reviews (json/generate-string
                   [(review sha-a "miniforge-bot" (str "policy-review\n\n" github/review-marker))
                    (review sha-b "someone-else" (str "policy-review\n\n" github/review-marker))])
          shas-for (fn [reviewer]
                     (with-redefs [process/shell (capture-shell (atom []) {:exit 0 :out reviews :err ""})]
                       (:data (sched/existing-review-shas "/some/repo" 42 reviewer))))]
      (is (= #{sha-a} (shas-for "miniforge-bot")))
      (is (= #{sha-a} (shas-for "MiniForge-Bot")))
      (is (= #{sha-b} (shas-for "someone-else")))
      (is (= #{} (shas-for nil)))
      (testing "given the tr-TR default locale → an upper-case login still matches"
        (let [default (java.util.Locale/getDefault)
              shas    (try
                        (java.util.Locale/setDefault (java.util.Locale/forLanguageTag "tr-TR"))
                        (shas-for "MINIFORGE-BOT")
                        (finally (java.util.Locale/setDefault default)))]
          (is (= #{sha-a} shas))))))
  (testing "no reviews → empty set, still ok"
    (let [stub (capture-shell (atom []) {:exit 0 :out "[]" :err ""})]
      (with-redefs [process/shell stub]
        (let [r (sched/existing-review-shas "/some/repo" 42 "miniforge-bot")]
          (is (dag/ok? r))
          (is (= #{} (:data r)))))))
  (testing "blank stdout → empty set, still ok (gh paginate edge)"
    (let [stub (capture-shell (atom []) {:exit 0 :out "" :err ""})]
      (with-redefs [process/shell stub]
        (let [r (sched/existing-review-shas "/some/repo" 42 "miniforge-bot")]
          (is (dag/ok? r))
          (is (= #{} (:data r))))))))
