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

(deftest ^{:stratum 0} test-the-github-token-comes-from-the-run-else-the-config-chain
  (let [asked (atom [])
        token (fn [ctx]
                (:github-token (release-publish/build-publish-context
                                (assoc ctx :execution/id "run") {:worktree-path "/wt"} nil)))]
    (with-redefs [config/resolve-token (fn [host-kind & _] (swap! asked conj host-kind) "chain-token")]
      (testing "given the execution opts' token, or the context's → it, and nothing else is asked"
        (is (= "opts-token" (token {:execution/opts {:github-token "opts-token"}})))
        (is (= "ctx-token" (token {:execution/github-token "ctx-token"})))
        (is (empty? @asked)))
      (testing "given neither → config's GitHub chain, whose `gh auth token` gives up after 10 s"
        (is (= "chain-token" (token {})))
        (is (= [:github] @asked))))))

(deftest ^{:stratum 0} test-a-release-without-a-pr-resolves-no-token
  (let [asked (atom 0)]
    (with-redefs [config/resolve-token (fn [& _] (swap! asked inc)
                                         (anomaly/anomaly :invalid-input "bad profile" {:profile/errors [:github]}))
                  release-executor/publish-release (fn [& _] {:success? true :artifacts [] :metrics {}})]
      (testing "given --no-pr, which neither pushes nor runs gh → no token, and the resolver is not called"
        (is (nil? (:github-token (release-publish/build-publish-context
                                  {:execution/id "run" :execution/opts {:create-pr? false}}
                                  {:worktree-path "/wt"} nil)))))
      (testing "given --no-pr and a credential chain that would be refused → the release completes"
        (is (= :completed (get-in (release-publish/publish-when-allowed
                                   {:phase {:result {:status :success :output {:release/prepared {}}}}
                                    :execution/id "run" :execution/opts {:create-pr? false} :worktree-path "/wt"})
                                  [:phase :result :output :release/status]))))
      (is (zero? @asked)))))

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

(deftest ^{:stratum 0} test-a-failed-publish-keeps-the-pr-it-opened
  (testing "given a publish that fails after the PR opened, its metrics naming the PR → the phase failure's data
            carries the PR's number and URL"
    (let [failed {:success? false :artifacts []
                  :errors   [{:type :origin-group :message "refused"}]
                  :metrics  {:pr-number 7 :pr-url "https://github.com/o/r/pull/7"}}
          result (with-redefs [release-executor/publish-release (constantly failed)]
                   (get-in (release-publish/publish-when-allowed
                            {:phase {:result {:status :success :output {:release/prepared {}}}}
                             :execution/id "run"
                             :execution/opts {:github-token "t" :create-pr? true}
                             :worktree-path "/wt"})
                           [:phase :result]))]
      (is (= [7 "https://github.com/o/r/pull/7"]
             [(get-in result [:error :data :metrics :pr-number]) (get-in result [:error :data :metrics :pr-url])])))))

(deftest ^{:stratum 0} test-a-release-hands-the-executor-a-string-token-or-its-refusal
  (let [published (atom [])
        with-pr   {:success? true :artifacts [{:artifact/content {:pr-url "https://example.com/pr/1"}}]
                   :metrics {}}
        publish   (fn [ctx resolved]
                    (with-redefs [config/resolve-token (fn [& _] resolved)
                                  release-executor/publish-release (fn [_prepared publish-context]
                                                                     (swap! published conj
                                                                            (:github-token publish-context))
                                                                     with-pr)]
                      (get-in (release-publish/publish-when-allowed
                               (merge {:phase {:result {:status :success
                                                        :output {:release/prepared {}}}}
                                       :execution/id "run"
                                       :worktree-path "/wt"}
                                      ctx))
                              [:phase :result])
                      (last @published)))
        refused   (anomaly/anomaly :invalid-input "profile.edn: :tokens :github must be a non-blank string"
                                   {:profile/errors [:github]})]
    (testing "given an anomaly from config's chain → the executor gets it, to refuse
              for a github.com origin"
      (is (= refused (publish {} refused))))
    (testing "given a token that is not a non-blank string, false included, or one
              with a NUL or a line break → :release/invalid-token naming its
              source, not its value, and no later source is tried"
      (doseq [[ctx resolved source] [[{} 4242 :config/resolve-token]
                                     [{} "  " :config/resolve-token]
                                     [{} "tok-4242\u0000x" :config/resolve-token]
                                     [{} "tok-4242\nx" :config/resolve-token]
                                     [{:execution/opts {:github-token "tok-4242\rx"}} nil :execution/opts]
                                     [{:execution/github-token 4242} nil :execution/github-token]
                                     [{:execution/opts {:github-token ""}} nil :execution/opts]
                                     [{:execution/opts {:github-token false}} "chain-token" :execution/opts]
                                     [{:execution/github-token false} "chain-token" :execution/github-token]]]
        (let [given (publish ctx resolved)]
          (is (= :release/invalid-token (get-in given [:anomaly/data :type])))
          (is (= source (get-in given [:anomaly/data :token/source])))
          (is (str/includes? (:anomaly/message given) (str source)))
          ;; :anomaly/at prints its nanoseconds and identity hash, which can hold 4242 by chance.
          (is (not (str/includes? (str (dissoc given :anomaly/at)) "4242")) "the value appears nowhere"))))
    (testing "given a string token, or none → the executor gets it as it is"
      (is (= "chain-token" (publish {} "chain-token")))
      (is (nil? (publish {} nil))))))
