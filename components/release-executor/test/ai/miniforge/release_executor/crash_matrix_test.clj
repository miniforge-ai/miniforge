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
(ns ai.miniforge.release-executor.crash-matrix-test
  "Recovery scenario C2: a release whose process dies at each point of
   publishing, then resumes. A crash is a JVM Error thrown from the fake
   remote, which (unlike an Exception) escapes the effect transaction
   after its durable claim, leaving the record mid-effect as a dead
   process would. The resume runs the whole release again over the same
   remote and effect store. Each case must end with one PR, or with an
   explicit unresolved failure; never with a success that has no PR or a
   second PR."
  (:require
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.release-executor.fake-remote :as remote]
   [ai.miniforge.release-executor.pipeline :as pipeline]
   [ai.miniforge.release-executor.pr-lookup :as pr-lookup]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} crash-on
  "A hook that dies the first time a command starts with `prefix`."
  [prefix]
  (let [fired (atom false)]
    (fn [_state line]
      (when (and (str/starts-with? line prefix) (compare-and-set! fired false true))
        (throw (Error. (str "crash at " prefix)))))))

(defn- ^{:stratum 0} fail-on
  "A hook that makes every command starting with one of `prefixes` fail
   without effect, as against an unreachable remote."
  [& prefixes]
  (fn [_state line]
    (when (some #(str/starts-with? line %) prefixes)
      {:exit-code 128 :stdout "" :stderr "fatal: unable to access the remote"})))

(defn- ^{:stratum 0} one-pr-and-success?
  "The resume succeeded with the one PR, and left no effect record
   mid-effect."
  [{:keys [resumed state]}]
  (and (:success? resumed)
       (= 1 (count (:prs state)))
       (= (get-in resumed [:metrics :pr-url]) (:url (first (:prs state))))
       (not-any? #(#{:proposed :committing :unknown-outcome} (:effect/state %))
                 (fx/list-records (:effect-store-dir state)))))

(defn ^{:stratum 0} release!
  "Release run `origin` over the fake remote `state` with `before`/`after`
   hooks, its context merged with CONTEXT, such as a :base-branch. A crash
   returns ::crashed."
  ([state origin before after] (release! state origin before after {}))
  ([state origin before after context]
   (try
     (pipeline/execute-release-phase
      {:workflow/artifacts [] :workflow/spec {:spec/description "Add the feature"}}
      (merge {:executor (remote/executor state before after) :environment-id "fake-env"
              :worktree-path "/tmp/wt" :create-pr? true
              :provenance {:workflow (random-uuid) :origin origin}
              :effect-store-dir (:effect-store-dir @state)}
             context)
      {:release-meta {:release/branch-name "feature/x"
                      :release/commit-message "feat: add the feature"
                      :release/pr-title "feat: add the feature"
                      :release/pr-body "## Summary\nAdds the feature"}})
     (catch Error _ ::crashed))))

(defn- ^{:stratum 0} mid-effect
  "RECORD when it is left mid-effect, else nil."
  [record]
  (when (#{:committing :unknown-outcome} (:effect/state record)) record))

(defn- ^{:stratum 0} unfetchable-parent
  "A hook that makes the fetch of feat/parent fail, as for a parent branch
   not on origin."
  [_state line]
  (when (str/starts-with? line "git fetch origin feat/parent")
    {:exit-code 1 :stdout "" :stderr "fatal: couldn't find remote ref feat/parent"}))

(defn- ^{:stratum 0} unanswered-lookup
  "A hook that makes the lookup into every base, a `gh pr list` with no
   `--base`, fail, so the reconciling probe gets no answer."
  [_state line]
  (when (and (str/starts-with? line "gh pr list") (not (str/includes? line "--base")))
    {:exit-code 1 :stdout "" :stderr "HTTP 502"}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} crash-then-resume
  "Release with a crash hook, then resume (release again) with `resume-before`.
   Returns {:crashed r1 :resumed r2 :state @state}."
  ([before after] (crash-then-resume before after (fn [_ _])))
  ([before after resume-before]
   (let [state  (atom (remote/initial-state))
         origin (random-uuid)
         r1     (release! state origin before after)
         r2     (release! state origin resume-before (fn [_ _]))]
     {:crashed r1 :resumed r2 :state @state})))

(deftest ^{:stratum 1} crash-during-the-checkpoint-test
  (testing "the release finished but the run died before checkpointing it:
            the resume releases again and finds the push and the PR"
    (let [state  (atom (remote/initial-state))
          origin (random-uuid)
          r1     (release! state origin (fn [_ _]) (fn [_ _]))
          r2     (release! state origin (fn [_ _]) (fn [_ _]))]
      (is (:success? r1))
      (is (one-pr-and-success? {:resumed r2 :state @state})))))

(deftest ^{:stratum 1} push-to-another-destination-is-not-confirmed-by-fetch-url-test
  (testing "origin pushes to a URL other than its fetch URL: ls-remote cannot
            speak for the push, so the outcome stays unresolved"
    (let [state  (atom (assoc (remote/initial-state) :push-url "git@github.com:o/mirror.git"))
          origin (random-uuid)
          _      (release! state origin (fn [_ _]) (crash-on "git push"))
          again  (release! state origin (fn [_ _]) (fn [_ _]))]
      (is (= :push-unresolved (-> again :errors first :type)))
      (is (empty? (:prs @state))))))

(deftest ^{:stratum 1} crash-after-the-push-to-a-private-origin-test
  (testing "origin answers ls-remote only with git credentials, as a private
            HTTPS remote does: the resume's probe asks for them and confirms
            the push, so the release ends with one PR"
    (let [state  (atom (assoc (remote/initial-state) :ls-remote-needs-credentials? true))
          origin (random-uuid)
          r1     (release! state origin (fn [_ _]) (crash-on "git push"))
          r2     (release! state origin (fn [_ _]) (fn [_ _]))]
      (is (= ::crashed r1))
      (is (one-pr-and-success? {:resumed r2 :state @state})))))

(deftest ^{:stratum 1} test-a-stored-pending-creation-is-settled-by-its-own-pr-only
  (testing "given a creation the run died in after gh opened the PR, which GitHub then retargeted to another base →
            the pending record read back from the store holds an Instant, the lookup into every base takes the PR as
            the creation's, and the release fails as :pr-unconfirmed with no second PR"
    (let [state  (atom (remote/initial-state))
          origin (random-uuid)
          _      (release! state origin (fn [_ _]) (crash-on "gh pr create"))
          stored (fx/list-records (:effect-store-dir @state))
          _      (swap! state update-in [:prs 0] assoc :base "feat/other")
          again  (release! state origin (fn [_ _]) (fn [_ _]))]
      (is (some #(instance? java.time.Instant (:effect/updated-at %)) stored)
          "the store reads :effect/updated-at back as an Instant")
      (is (= :pr-unconfirmed (-> again :errors first :type)))
      (is (= 1 (count (:prs @state))))))
  (testing "given a creation the run died in before gh opened a PR, and only an older PR from the branch into another
            base → the stored record's lookup does not take it: the creation stays pending, the release fails as
            :pr-unresolved, and no PR is opened"
    (let [state  (atom (remote/initial-state))
          origin (random-uuid)
          _      (release! state origin (crash-on "gh pr create") (fn [_ _]))
          _      (swap! state update :prs conj
                        {:number 1 :url "https://github.com/o/r/pull/1" :state "MERGED" :head (:head @state)
                         :head-sha "sha-old" :base "feat/old" :created-at "2020-01-01T00:00:00Z"})
          again  (release! state origin (fn [_ _]) (fn [_ _]))]
      (is (= :pr-unresolved (-> again :errors first :type)))
      (is (= 1 (count (:prs @state))))
      (is (some #(#{:committing :unknown-outcome} (:effect/state %))
                (fx/list-records (:effect-store-dir @state)))
          "the creation stays pending"))))

(deftest ^{:stratum 1} test-later-attempts-judge-a-pending-creation-by-its-first-dispatch
  (testing "given a creation the run died in after gh opened the PR, which GitHub created 5 s after the dispatch and
            then retargeted, and two later attempts → each attempt's probe compares createdAt with the first
            dispatch's time, read from a stored record no attempt advanced first; the PR is matched and the release
            fails as :pr-unconfirmed with no second PR, whether the first later lookup answers or not"
    (doseq [[case second-hook second-type] [["the first later lookup answers" (fn [_ _]) :pr-unconfirmed]
                                            ["the first later lookup gets no answer" unanswered-lookup
                                             :pr-unresolved]]]
      (let [state   (atom (remote/initial-state))
            origin  (random-uuid)
            _       (release! state origin (fn [_ _]) (crash-on "gh pr create"))
            pending (some mid-effect (fx/list-records (:effect-store-dir @state)))
            at      (:effect/updated-at pending)
            _       (swap! state update-in [:prs 0] assoc :base "feat/other"
                           :created-at (str (.plusSeconds ^java.time.Instant at 5)))
            seen    (atom [])
            again!  (fn [hook]
                      (with-redefs [pr-lookup/this-creation? (let [f pr-lookup/this-creation?]
                                                               (fn [pr intended recorded-at margin]
                                                                 (swap! seen conj recorded-at)
                                                                 (f pr intended recorded-at margin)))]
                        (-> (release! state origin hook (fn [_ _])) :errors first :type)))
            retry-1 (again! second-hook)
            stored  (some mid-effect (fx/list-records (:effect-store-dir @state)))
            retry-2 (again! (fn [_ _]))]
        (is (some? pending) case)
        (is (= second-type retry-1) case)
        (when (= :pr-unresolved retry-1)
          (is (= pending stored) (str case ": the attempt that got no answer left the record as it was")))
        (is (= :pr-unconfirmed retry-2) case)
        (is (seq @seen) case)
        (is (every? #{at} @seen) case)
        (is (= 1 (count (:prs @state))) case)))))

(deftest ^{:stratum 1} test-a-retry-into-another-base-settles-only-a-pr-opened-after-the-dispatch
  (testing "given a release into feat/parent that died after gh opened its PR, and a retry whose feat/parent fetch
            fails, so it releases into main → the lookup into every base takes the PR GitHub created after the
            dispatch, and the release fails as :pr-unconfirmed naming feat/parent; given that PR created before the
            dispatch less the margin → the creation stays pending as :pr-unresolved; one PR either way"
    (doseq [[case created expected] [["created after the dispatch" nil :pr-unconfirmed]
                                     ["created before the dispatch" "2020-01-01T00:00:00Z" :pr-unresolved]]]
      (let [state  (atom (remote/initial-state))
            origin (random-uuid)
            _      (release! state origin (fn [_ _]) (crash-on "gh pr create") {:base-branch "feat/parent"})
            _      (when created (swap! state assoc-in [:prs 0 :created-at] created))
            again  (release! state origin unfetchable-parent (fn [_ _]) {:base-branch "feat/parent"})]
        (is (= "feat/parent" (get-in @state [:prs 0 :base])) case)
        (is (= expected (-> again :errors first :type)) case)
        (when (= :pr-unconfirmed expected)
          (is (str/includes? (str (-> again :errors first :message)) "\"feat/parent\"") case))
        (is (= 1 (count (:prs @state))) case)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} crash-before-the-push-reaches-the-remote-test
  (let [run (crash-then-resume (crash-on "git push") (fn [_ _]))]
    (is (= ::crashed (:crashed run)))
    (is (one-pr-and-success? run) "the resume pushes and opens one PR")))

(deftest ^{:stratum 2} crash-after-the-push-reached-the-remote-test
  (let [run (crash-then-resume (fn [_ _]) (crash-on "git push"))]
    (is (= ::crashed (:crashed run)))
    (is (one-pr-and-success? run) "origin confirms the push; one PR")))

(deftest ^{:stratum 2} crash-after-the-pr-was-opened-test
  (let [run (crash-then-resume (fn [_ _]) (crash-on "gh pr create"))]
    (is (= ::crashed (:crashed run)))
    (is (one-pr-and-success? run) "the lookup finds the PR; no second one")))

(deftest ^{:stratum 2} unconfirmable-outcome-is-an-explicit-failure-test
  (testing "crash after the push, and origin unreachable on resume"
    (let [{:keys [resumed state]} (crash-then-resume (fn [_ _]) (crash-on "git push")
                                                     (fail-on "git ls-remote" "git push"))]
      (is (not (:success? resumed)))
      (is (= :push-unresolved (-> resumed :errors first :type)))
      (is (empty? (:prs state)))))
  (testing "crash after the PR opened, and GitHub unreachable on resume"
    (let [{:keys [resumed state]} (crash-then-resume (fn [_ _]) (crash-on "gh pr create")
                                                     (fail-on "gh pr list"))]
      (is (not (:success? resumed)))
      (is (= :pr-lookup-failed (-> resumed :errors first :type)))
      (is (= 1 (count (:prs state)))))))

(deftest ^{:stratum 2} crash-after-the-pr-with-a-lagging-lookup-test
  (testing "the resume's first lookup lists no PR yet; reconciling the creation
            record asks again, finds it, and reuses it"
    (let [lagged (atom false)
          lag    (fn [_state line]
                   (when (and (str/starts-with? line "gh pr list")
                              (compare-and-set! lagged false true))
                     {:exit-code 0 :stdout "" :stderr ""}))
          run    (crash-then-resume (fn [_ _]) (crash-on "gh pr create") lag)]
      (is (one-pr-and-success? run)))))

(deftest ^{:stratum 2} timed-out-push-is-reconciled-not-retried-blind-test
  (testing "a push the runtime stopped at its deadline after it reached origin is
            recorded as an unknown outcome and confirmed by origin on resume"
    (let [timeout (let [fired (atom false)]
                    (fn [state line]
                      (when (and (str/starts-with? line "git push") (compare-and-set! fired false true))
                        (remote/answer! state line)
                        {:exit-code 124 :stdout "" :stderr "timed out"})))
          {:keys [crashed resumed state]} (crash-then-resume timeout (fn [_ _]))]
      (is (= :push-unresolved (-> crashed :errors first :type))
          "the attempt that timed out does not claim a result")
      (is (one-pr-and-success? {:resumed resumed :state state})))))

(deftest ^{:stratum 2} reconciled-pr-is-judged-like-a-listed-one-test
  (testing "the PR a reconciling lookup finds was closed meanwhile: the release
            fails instead of reporting it"
    (let [lagged (atom false)
          lag    (fn [state line]
                   (when (and (str/starts-with? line "gh pr list")
                              (compare-and-set! lagged false true))
                     (swap! state update-in [:prs 0] assoc :state "CLOSED")
                     {:exit-code 0 :stdout "" :stderr ""}))
          {:keys [resumed state]} (crash-then-resume (fn [_ _]) (crash-on "gh pr create") lag)]
      (is (not (:success? resumed)))
      (is (= :pr-closed (-> resumed :errors first :type)))
      (is (= 1 (count (:prs state)))))))

(deftest ^{:stratum 2} interrupted-push-is-an-unknown-outcome-test
  (testing "a push interrupted (exit 130) after it reached origin is not marked
            failed; the resume confirms it with origin"
    (let [interrupt (let [fired (atom false)]
                      (fn [state line]
                        (when (and (str/starts-with? line "git push") (compare-and-set! fired false true))
                          (remote/answer! state line)
                          {:exit-code 130 :stdout "" :stderr "interrupted"})))
          {:keys [crashed resumed state]} (crash-then-resume interrupt (fn [_ _]))]
      (is (= :push-unresolved (-> crashed :errors first :type)))
      (is (one-pr-and-success? {:resumed resumed :state state})))))
