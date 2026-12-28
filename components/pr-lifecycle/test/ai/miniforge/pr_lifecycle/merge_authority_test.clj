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
(ns ai.miniforge.pr-lifecycle.merge-authority-test
  "Provider-effect tests for granted and denied pull-request merges."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.pr-lifecycle.merge :as merge]
   [ai.miniforge.pr-lifecycle.merge-authority :as authority]
   [ai.miniforge.pr-lifecycle.merge-readiness :as readiness]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} merge-context
  []
  {:dag-id (random-uuid)
   :run-id (random-uuid)
   :task-id (random-uuid)
   :pr-id 123
   :effect-store-dir
   (str (.toFile (Files/createTempDirectory
                  "merge-effects" (into-array FileAttribute []))))
   :grant-breach-dir
   (.getCanonicalPath (.toFile (Files/createTempDirectory
                                "merge-grants" (into-array FileAttribute []))))})

(def ^{:stratum 0} head-sha "0123456789abcdef0123456789abcdef01234567")

(defn- ^{:stratum 0} ready-result
  [& _]
  {:ready? true :checks {} :blocking []})

(defn- ^{:stratum 0} issued-merge-grant
  [request now scope-overrides expires-at]
  (grant/issue
   {:principal "runtime:test"
    :effect-class :effect/merge
    :scope (merge (select-keys request
                               [:effect/id :workflow-run/id :pr/repo :pr/number
                                :pr/head-sha])
                  scope-overrides)
    :constraints {:constraint/max-count 1}
    :delegable? false
    :expires-at expires-at}
   now))

(defn- ^{:stratum 0} repository-result
  [_]
  (dag/ok {:pr/repo "miniforge-ai/miniforge"}))

(deftest ^{:stratum 0} readiness-blockers-deny-the-envelope-test
  (is (= [:merge-readiness/ci-not-green]
         (mapv :rule-id
               (:blocking (authority/readiness-classification
                           {:ready? true :blocking [:ci-not-green]})))))
  (is (= [:merge-readiness/readiness-unknown]
         (mapv :rule-id
               (:blocking (authority/readiness-classification {}))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} head-result
  [& _]
  (dag/ok {:pr/head-sha head-sha}))

(deftest ^{:stratum 1} unready-merge-is-refused-at-issuance-test
  (testing "readiness the caller evaluated reaches the issuer's preflight"
    (let [context (merge-context)
          target {:pr/repo "miniforge-ai/miniforge" :pr/number 123
                  :pr/head-sha head-sha}
          refused (authority/prepare context (random-uuid) target
                                     {:ready? false :blocking [:ci-not-green]}
                                     :squash (Instant/now))]
      (is (= :unauthorized (:anomaly/type refused))
          "issuance refuses an unready merge instead of granting it")
      (is (= :anomalies.execution-grant/refused
             (:anomaly/subtype refused))))))

(defn- ^{:stratum 1} attempt-with-issuer
  [issuer]
  (let [merge-calls (atom 0)
        context (merge-context)]
    (with-redefs [readiness/evaluate ready-result
                  merge/read-pr-head (constantly (dag/ok {:pr/head-sha head-sha}))
                  merge/read-repository repository-result
                  grant/issue-for-effect issuer
                  merge/merge-pr!
                  (fn [_ _ & _]
                    (swap! merge-calls inc)
                    (dag/ok {:merged? true :method :squash}))]
      {:result (merge/attempt-merge "/tmp" 123
                                    merge/default-merge-policy context)
       :merge-calls @merge-calls})))

(deftest ^{:stratum 1} unreadable-head-never-invokes-merge-test
  (let [merge-calls (atom 0)]
    (with-redefs [readiness/evaluate ready-result
                  merge/read-pr-head (fn [& _] (dag/err :head-unavailable "x"))
                  merge/read-repository repository-result
                  merge/merge-pr! (fn [& _] (swap! merge-calls inc) (dag/ok {}))]
      (let [result (merge/attempt-merge "/tmp" 123 merge/default-merge-policy
                                        (merge-context))]
        (is (= :head-unavailable (get-in result [:error :code])))
        (is (zero? @merge-calls))))))

(deftest ^{:stratum 1} a-failed-registration-revokes-the-issued-grant-test
  (let [context (merge-context)
        register grant/register!]
    (with-redefs [grant/register!
                  (fn [dir issued]
                    (register dir issued)
                    (anomaly/anomaly :unavailable "publication not confirmed" {}))]
      (let [refused (authority/prepare context (random-uuid)
                                       {:pr/repo "miniforge-ai/miniforge" :pr/number 123
                                        :pr/head-sha head-sha}
                                       {:ready? true :blocking []} :squash (Instant/now))]
        (is (anomaly/anomaly? refused))
        (is (= :revocation/superseded
               (:grant/revocation-reason
                (grant/current (:grant-breach-dir context)
                               (get-in refused [:anomaly/data :grant/id])))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} governed-merge-records-authority-before-provider-test
  (let [context (merge-context)
        at-command (atom nil)]
    (with-redefs [readiness/evaluate ready-result
                  merge/read-pr-head head-result
                  merge/read-repository repository-result
                  merge/merge-pr!
                  (fn [_ _ & _]
                    (reset! at-command
                            (first (fx/list-records
                                    (:effect-store-dir context))))
                    (dag/ok {:merged? true :method :squash}))
                  merge/run-gh-command
                  (fn [_ _]
                    (dag/ok {:output "{\"state\":\"MERGED\",\"mergeCommit\":{\"oid\":\"real-squash-sha\"}}"}))]
      (let [result (merge/attempt-merge "/tmp" 123
                                        merge/default-merge-policy context)]
        (is (dag/ok? result))
        (is (= "real-squash-sha" (get-in result [:data :merge/sha])))
        (is (= :committing (:effect/state @at-command)))
        (is (= :granted (:effect/authority @at-command)))
        (is (uuid? (:effect/grant-id @at-command)))
        (is (uuid? (:effect/envelope-id @at-command)))
        (is (= (:effect/id @at-command)
               (get-in @at-command [:effect/proposal :effect/id])))
        (is (= (:run-id context)
               (get-in @at-command [:effect/proposal :workflow-run/id])))
        (is (= "miniforge-ai/miniforge"
               (get-in @at-command [:effect/proposal :pr/repo])))
        (is (= 123 (get-in @at-command [:effect/proposal :pr/number])))
        (is (= head-sha (get-in @at-command [:effect/proposal :pr/head-sha])))
        (is (= :granted
               (:effect/authority
                (first (fx/list-records (:effect-store-dir context))))))))))

(deftest ^{:stratum 2} pending-auto-merge-is-not-completed-test
  (with-redefs [readiness/evaluate ready-result
                merge/read-pr-head head-result
                merge/read-repository repository-result
                merge/merge-pr!
                (fn [_ _ & _] (dag/ok {:merged? true :method :squash}))
                merge/run-gh-command
                (fn [_ _]
                  (dag/ok {:output "{\"state\":\"OPEN\",\"mergeCommit\":null}"}))]
    (let [result (merge/attempt-merge "/tmp" 123
                                      merge/default-merge-policy
                                      (merge-context))]
      (is (dag/ok? result))
      (is (false? (get-in result [:data :merged?])))
      (is (true? (get-in result [:data :auto-merge/enabled?])))
      (is (nil? (get-in result [:data :merge/sha]))))))

(deftest ^{:stratum 2} uncertain-merge-does-not-claim-auto-merge-test
  (with-redefs [readiness/evaluate ready-result
                merge/read-pr-head head-result
                merge/read-repository repository-result
                merge/merge-pr!
                (fn [_ _ & _] (throw (ex-info "provider disconnected" {})))]
    (let [result (merge/attempt-merge "/tmp" 123
                                      merge/default-merge-policy
                                      (merge-context))]
      (is (dag/err? result))
      (is (= :merge-outcome-unknown (get-in result [:error :code])))
      (is (= :unknown-outcome
             (get-in result [:error :data :effect/state])))
      (is (= "provider disconnected"
             (get-in result [:error :data :effect/failure])))
      (is (nil? (get-in result [:data :auto-merge/enabled?]))))))

(deftest ^{:stratum 2} provider-merge-is-bound-to-the-head-commit-test
  (let [calls (atom [])]
    (with-redefs [readiness/evaluate ready-result
                  merge/read-pr-head head-result
                  merge/read-repository repository-result
                  merge/run-gh-command
                  (fn [args _]
                    (swap! calls conj args)
                    (dag/ok {:output "{\"state\":\"MERGED\",\"mergeCommit\":{\"oid\":\"squash\"}}"}))]
      (merge/attempt-merge "/tmp" 123 merge/default-merge-policy
                           (merge-context))
      (let [merge-call (first (filter #(= ["gh" "pr" "merge"] (take 3 %))
                                      @calls))]
        (is (= ["--match-head-commit" head-sha] (take-last 2 merge-call))
            (str "gh pr merge must name the authorized head, saw: "
                 (pr-str merge-call)))
        (is (not-any? #{"--auto"} merge-call)
            "a deferred auto-merge would not stay bound to the head")))))

(deftest ^{:stratum 2} denied-authority-never-invokes-merge-test
  (testing "an absent grant cannot be registered, so nothing fires"
    (let [{:keys [result merge-calls]} (attempt-with-issuer
                                        (fn [_ _ _] nil))]
      (is (dag/err? result))
      (is (= :merge-authority-unavailable (get-in result [:error :code])))
      (is (zero? merge-calls))))
  (testing "a mismatched grant denies before the provider mutation"
    (let [issuer (fn [_ request now]
                   (issued-merge-grant request now
                                       {:pr/repo "other/repository"}
                                       (.plusSeconds now 60)))
          {:keys [result merge-calls]} (attempt-with-issuer issuer)]
      (is (dag/err? result))
      (is (= :merge-authority-denied (get-in result [:error :code])))
      (is (zero? merge-calls))))
  (testing "a grant bound to another head commit denies before the provider mutation"
    (let [issuer (fn [_ request now]
                   (issued-merge-grant request now
                                       {:pr/head-sha (apply str (repeat 40 "f"))}
                                       (.plusSeconds now 60)))
          {:keys [result merge-calls]} (attempt-with-issuer issuer)]
      (is (= :merge-authority-denied (get-in result [:error :code])))
      (is (zero? merge-calls))))
  (testing "an expired grant denies before the provider mutation"
    (let [issuer (fn [_ request now]
                   (issued-merge-grant request now {}
                                       (.minusSeconds now 1)))
          {:keys [result merge-calls]} (attempt-with-issuer issuer)]
      (is (dag/err? result))
      (is (= :merge-authority-denied (get-in result [:error :code])))
      (is (zero? merge-calls)))))

(deftest ^{:stratum 2} a-failed-merge-revokes-its-grant-test
  (let [context (merge-context)
        issued (atom nil)
        issue grant/issue-for-effect]
    (with-redefs [readiness/evaluate ready-result
                  merge/read-pr-head head-result
                  merge/read-repository repository-result
                  grant/issue-for-effect (fn [& args] (reset! issued (apply issue args)))
                  merge/merge-pr! (fn [& _] (dag/err :gh-command-failed "closed"))]
      (let [result (merge/attempt-merge "/tmp" 123 merge/default-merge-policy
                                        context)]
        (is (= :merge-failed (get-in result [:error :code])))
        (is (= :revocation/superseded
               (:grant/revocation-reason
                (grant/current (:grant-breach-dir context)
                               (:grant/id @issued)))))))))

(deftest ^{:stratum 2} a-denied-merge-revokes-its-grant-test
  (let [context (merge-context)
        issued (atom nil)
        issue grant/issue-for-effect]
    (with-redefs [readiness/evaluate ready-result
                  merge/read-pr-head head-result
                  merge/read-repository repository-result
                  grant/issue-for-effect
                  (fn [dir request now]
                    (reset! issued (issue dir request now)))
                  authority/permitted? (constantly false)
                  merge/merge-pr! (fn [& _] (dag/ok {}))]
      (merge/attempt-merge "/tmp" 123 merge/default-merge-policy context)
      (is (some? (:grant/revoked-at
                  (grant/current (:grant-breach-dir context)
                                 (:grant/id @issued)))))
      (is (empty? (fx/list-records (:effect-store-dir context)))
          "a denied merge writes no proposal"))))

(deftest ^{:stratum 2} a-failed-revocation-is-reported-test
  (with-redefs [readiness/evaluate ready-result
                merge/read-pr-head head-result
                merge/read-repository repository-result
                merge/merge-pr! (fn [& _] (dag/err :gh-command-failed "closed"))
                grant/revoke-stored!
                (fn [& _] (anomaly/anomaly :unavailable "registry unwritable" {}))]
    (let [result (merge/attempt-merge "/tmp" 123 merge/default-merge-policy
                                      (merge-context))]
      (is (= :merge-failed (get-in result [:error :code])))
      (is (anomaly/anomaly?
           (get-in result [:error :data :grant/revocation-failure]))))))
