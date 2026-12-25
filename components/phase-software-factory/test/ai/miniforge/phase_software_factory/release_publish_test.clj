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
(ns ai.miniforge.phase-software-factory.release-publish-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.phase-software-factory.release-publish :as release-publish]
   [ai.miniforge.release-executor.interface :as release-executor]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} provenance-origin-is-the-run-lineage-test
  (let [origin (fn [ctx]
                 (get-in (release-publish/build-publish-context
                          (assoc ctx :execution/opts {:github-token "t"}) {:worktree-path "/wt"} nil)
                         [:provenance :origin]))]
    (testing "a DAG task: the parent's lineage from its input"
      (is (= "parent-origin" (origin {:execution/id "task-run"
                                      :execution/origin-id "task-run"
                                      :execution/input {:workflow/origin-id "parent-origin"}}))))
    (testing "a DAG task checkpointed before lineage was recorded: its parent"
      (is (= "parent-run" (origin {:execution/id "task-run"
                                   :execution/origin-id "task-run"
                                   :execution/input {:workflow/parent-id "parent-run"}}))))
    (testing "a resumed attempt: the run it continues"
      (is (= "first-run" (origin {:execution/id "attempt-2" :execution/origin-id "first-run"}))))
    (testing "a context with no lineage recorded: its own id"
      (is (= "run" (origin {:execution/id "run"}))))))

(deftest ^{:stratum 0} the-github-token-comes-from-the-run-else-the-config-chain-test
  (let [asked (atom [])
        token (fn [ctx]
                (:github-token (release-publish/build-publish-context
                                (assoc ctx :execution/id "run") {:worktree-path "/wt"} nil)))]
    (with-redefs [config/resolve-token (fn [host-kind & _] (swap! asked conj host-kind) "chain-token")]
      (testing "the execution opts' token, then the context's, ask nothing else"
        (is (= "opts-token" (token {:execution/opts {:github-token "opts-token"}})))
        (is (= "ctx-token" (token {:execution/github-token "ctx-token"})))
        (is (empty? @asked)))
      (testing "without either, config's GitHub chain, whose `gh auth token`
                gives up after 10 s"
        (is (= "chain-token" (token {})))
        (is (= [:github] @asked))))))

(deftest ^{:stratum 0} create-pr-option-test
  (let [create-pr? (fn [opts config]
                     (:create-pr? (release-publish/build-publish-context
                                   {:execution/id "run" :execution/opts (assoc opts :github-token "t")}
                                   (assoc config :worktree-path "/wt") nil)))]
    (testing "an explicit false in the execution opts is honoured"
      (is (false? (create-pr? {:create-pr? false} {}))))
    (testing "absent from opts: the phase config, else true"
      (is (false? (create-pr? {} {:create-pr? false})))
      (is (true? (create-pr? {} {}))))))

(deftest ^{:stratum 0} publish-requires-the-pr-it-was-asked-for-test
  (let [publish (fn [create-pr? exec-result]
                  (with-redefs [release-executor/publish-release (constantly exec-result)]
                    (get-in (release-publish/publish-when-allowed
                             {:phase {:result {:status :success
                                               :output {:release/prepared {}}}}
                              :execution/id "run"
                              :execution/opts {:github-token "t" :create-pr? create-pr?}
                              :worktree-path "/wt"})
                            [:phase :result])))
        no-pr {:success? true :artifacts [{:artifact/content {:branch "b"}}] :metrics {}}]
    (testing "asked for a PR, none reported: the release fails"
      (is (= :release/pr-missing (get-in (publish true no-pr) [:error :data :type]))))
    (testing "no PR asked for: the push alone completes"
      (is (= :completed (get-in (publish false no-pr) [:output :release/status]))))))

(deftest ^{:stratum 0} a-release-uses-only-a-string-token-test
  (let [published (atom 0)
        publish   (fn [ctx resolved]
                    (with-redefs [config/resolve-token (fn [& _] resolved)
                                  release-executor/publish-release (fn [& _] (swap! published inc)
                                                                     {:success? true :artifacts [] :metrics {}})]
                      (get-in (release-publish/publish-when-allowed
                               (merge {:phase {:result {:status :success
                                                        :output {:release/prepared {}}}}
                                       :execution/id "run"
                                       :execution/opts {:create-pr? false}
                                       :worktree-path "/wt"}
                                      ctx))
                              [:phase :result])))
        refused   (anomaly/anomaly :invalid-input "profile.edn: :tokens :github must be a non-blank string"
                                   {:profile/errors [:github]})]
    (testing "an anomaly from config's chain fails the release with it, and nothing is pushed"
      (let [r (publish {} refused)]
        (is (= (:anomaly/message refused) (get-in r [:error :message])))
        (is (= refused (get-in r [:error :data :anomaly])))
        (is (= {:release/prepared {}} (:output r)) "the prepared output is kept")))
    (testing "a token that is not a non-blank string fails with :release/invalid-token naming its source, not its value"
      (doseq [[ctx resolved source] [[{} 4242 :config/resolve-token]
                                     [{} "  " :config/resolve-token]
                                     [{:execution/github-token 4242} nil :execution/github-token]
                                     [{:execution/opts {:create-pr? false :github-token ""}} nil :execution/opts]]]
        (let [r (publish ctx resolved)]
          (is (= :release/invalid-token (get-in r [:error :data :type])))
          (is (= source (get-in r [:error :data :anomaly :anomaly/data :token/source])))
          (is (str/includes? (get-in r [:error :message]) (str source)))
          (is (not (str/includes? (str r) "4242")) "the value appears nowhere"))))
    (is (zero? @published) "no refused token reached the executor")
    (testing "a string token, or none, publishes as before"
      (is (= :completed (get-in (publish {} "chain-token") [:output :release/status])))
      (is (= :completed (get-in (publish {} nil) [:output :release/status])))
      (is (= 2 @published)))))
