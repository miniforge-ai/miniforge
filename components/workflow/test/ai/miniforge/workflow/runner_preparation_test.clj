;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.runner-preparation-test
  (:require [ai.miniforge.dag-executor.interface :as dag-exec]
            [ai.miniforge.llm.interface :as llm]
            [ai.miniforge.workflow.boundary.environment :as boundary]
            [ai.miniforge.workflow.runner-environment :as environment]
            [ai.miniforge.workflow.runner-preparation :as preparation]
            [clojure.test :refer [deftest is testing]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pipeline
  [{:name :a :owned-input-keys #{:a/record}} {:name :b}])

(deftest ^{:stratum 0} the-agent-capsule-exec-runs-in-the-capsule-checkout
  ;; A runner-acquired capsule records the host worktree as :worktree-path;
  ;; the capsule's own checkout is :capsule-workdir (/workspace by default).
  (let [seen (atom nil)
        copied (atom nil)]
    (with-redefs [dag-exec/execute! (fn [_executor _env-id cmd _opts]
                                      (reset! seen cmd)
                                      {:ok? true :data {:stdout "" :stderr "" :exit-code 0}})
                  dag-exec/copy-to! (fn [_executor env-id _local remote]
                                      (reset! copied [env-id remote])
                                      {:ok? true :data {}})]
      (let [ctx (preparation/build-initial-context
                 {:workflow/id :t :workflow/version "1.0.0" :workflow/pipeline [{:phase :done}]}
                 {:task "x"}
                 {:execution-mode :governed :executor ::capsule :environment-id "env-1"
                  :worktree-path "/host/worktrees/task-1" :capsule-workdir "/workspace"}
                 (constantly nil))]
        ((:execution/exec-fn ctx) ["true"] {:stdin "p"})
        (is (= "env-1" (first @copied)) "the prompt is copied into the capsule")
        (is (= ["/workspace" (second @copied) "true"] (take-last 3 @seen)))))))

(deftest ^{:stratum 0} test-a-run-handed-a-non-executor-is-refused-before-it-runs
  (doseq [executor [::not-an-executor {:type :worktree}]]
    (testing (str "given " (pr-str executor) " as the :executor → an :anomalies/incorrect refusal naming its type,
                  before any environment is acquired or a phase runs")
      (let [anomaly (try+ (preparation/acquire-environment {:workflow/id :test} {} {:executor executor :environment-id "env-1"})
                          nil
                          (catch [:anomaly/category :anomalies/incorrect] refusal refusal))]
        (is (some? anomaly))
        (is (= (type executor) (:executor/type anomaly)))
        (is (re-find #"not a TaskExecutor" (str (:anomaly/message anomaly))))))))

(deftest ^{:stratum 0} test-a-runs-environment-is-its-opts-else-its-checkpoints
  (let [checkpoint {:execution/environment-id       "env-old"
                    :execution/environment-metadata {:image-digest "sha256:old"}}]
    (testing "given opts naming a capsule → its executor, id and metadata, not the checkpoint's"
      (is (= {:execution/executor             :executor
              :execution/environment-id       "env-new"
              :execution/environment-metadata {:image-digest "sha256:new"}}
             (preparation/environment-context checkpoint {:executor             :executor
                                                          :environment-id       "env-new"
                                                          :environment-metadata {:image-digest "sha256:new"}}))))
    (testing "given opts without metadata → the checkpoint's metadata, and no executor or id"
      (is (= {:execution/executor             nil
              :execution/environment-id       nil
              :execution/environment-metadata {:image-digest "sha256:old"}}
             (preparation/environment-context checkpoint {}))))))

(deftest ^{:stratum 0} pinned-start-requires-acquisition-and-the-actual-expected-head
  (doseq [[acquired actual accepted?] [[nil nil false]
                                       [{:executor :fixture :environment-id :fixture :worktree-path "/fixture"} "wrong" false]
                                       [{:executor :fixture :environment-id :fixture :worktree-path "/fixture"} "expected" true]]]
    (let [released (atom [])]
      (with-redefs [environment/acquire-execution-environment! (constantly acquired)
                    boundary/head-sha (constantly actual)
                    dag-exec/release-environment! (fn [executor id] (swap! released conj [executor id]))]
        (let [invoke #(preparation/acquire-environment {:workflow/id :test} {}
                                                       {:execution-mode :local :expected-start-commit "expected"})]
          (if accepted?
            (is (= acquired (first (invoke))))
            (is (thrown? Exception (invoke))))
          (is (= (if (and acquired (not accepted?)) [[:fixture :fixture]] []) @released)))))))

(deftest ^{:stratum 0} test-a-callers-timeout-acquires-nothing
  (testing "given opts that carry a caller's timeout → no capsule is
            acquired, and the run fails with that timeout"
    (let [calls   (atom 0)
          timeout {:anomaly/category :anomalies.executor/timeout}]
      (with-redefs [environment/acquire-execution-environment! (fn [& _] (swap! calls inc) nil)]
        (let [[acquired opts] (preparation/acquire-environment
                               {:workflow/id :test} {}
                               {:execution-mode :governed :execution/timed-out-before-start timeout})]
          (is (nil? acquired))
          (is (= timeout (:execution/timed-out-before-start opts)) "the run fails with the caller's timeout")
          (is (zero? @calls) "a caller that timed out acquiring its capsule gets no other")))))
  (doseq [[given run-limit] [["the deadline passed" {:time-limit-ms 1000 :deadline-ms 1}]
                             ["no :run-time-limit, so a deadline in the future" nil]]]
    (testing (str "given a caller's capsule and timeout with its cause, and " given " → that
                   timeout is kept, and no egress warning is given for a run that starts no phase")
      (let [warned  (atom 0)
            timeout {:anomaly/category :anomalies.executor/timeout :timeout/cause :timeout}]
        (with-redefs [environment/warn-pre-acquired-egress! (fn [_] (swap! warned inc))]
          (let [[_ opts] (preparation/acquire-environment
                          {:workflow/id :test} {}
                          (cond-> {:execution-mode :governed
                                   :executor (reify dag-exec/TaskExecutor (executor-type [_] :docker))
                                   :environment-id "env-1"
                                   :execution/timed-out-before-start timeout}
                            run-limit (assoc :run-time-limit run-limit)))]
            (is (= timeout (:execution/timed-out-before-start opts)))
            (is (zero? @warned))))))))

(defn- ^{:stratum 0} counting-client
  "A claude client whose exec functions count their calls in `calls` and
   start nothing."
  [calls]
  (let [exec-fn (fn [& _] (swap! calls inc) {:out "" :err "" :exit 0})]
    (llm/create-client {:backend :claude :exec-fn exec-fn :stream-exec-fn exec-fn})))

(def ^{:stratum 0} resume-opts
  "Options that restore a run from a machine snapshot instead of starting it."
  {:resume-machine-snapshot {:execution/mode :governed :execution/id (random-uuid)}
   :resume-phase-results {}
   :resume-reset-terminal? true})

(defn- ^{:stratum 0} context-for
  "The initial context of a run in `mode` whose LLM client is `client`,
   with `extra` options (`resume-opts` for a restored run)."
  ([mode client] (context-for mode client {}))
  ([mode client extra]
   (preparation/build-initial-context
    {:workflow/id :t :workflow/version "1.0.0" :workflow/pipeline [{:phase :done}]}
    {:task "x"}
    (cond-> (merge {:execution-mode mode :llm-backend client} extra)
      (= :governed mode) (assoc :executor ::capsule :environment-id "env-1"
                                :worktree-path "/host/worktrees/task-1"
                                :capsule-workdir "/workspace"))
    (constantly nil))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-governed-run-context-carries-a-governed-client
  (let [calls (atom 0)
        ctx (context-for :governed (counting-client calls))]
    (is (llm/client-governed? (:llm-backend ctx)))
    (is (llm/client-governed? (get-in ctx [:execution/opts :llm-backend])))
    (is (= :anomalies.llm/host-exec-refused
           (get-in (llm/complete (:llm-backend ctx) {:prompt "p"}) [:anomaly :anomaly/subtype])))
    (is (zero? @calls))))

(deftest ^{:stratum 1} a-restored-governed-run-context-carries-a-governed-client
  (let [ctx (context-for :governed (counting-client (atom 0)) resume-opts)]
    (is (= (get-in resume-opts [:resume-machine-snapshot :execution/id]) (:execution/id ctx))
        "the context was restored from the snapshot")
    (is (llm/client-governed? (:llm-backend ctx)))))

(deftest ^{:stratum 1} a-local-run-context-keeps-its-client
  (let [client (counting-client (atom 0))]
    (is (identical? client (:llm-backend (context-for :local client))))))

(deftest ^{:stratum 1} a-fresh-run-drops-lifecycle-owned-input
  (is (= {:task "x"} (preparation/admit-input pipeline {:task "x" :a/record {:forged true}} {}))))

(deftest ^{:stratum 1} a-resume-keeps-its-checkpointed-input-whole
  (let [input {:task "x" :a/record {:phase :a}}]
    (is (= input (preparation/admit-input pipeline input {:resume-phase-results {:a {}}})))
    (is (= input (preparation/admit-input pipeline input {:resume-machine-snapshot {}})))))

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.runner-preparation-test))
