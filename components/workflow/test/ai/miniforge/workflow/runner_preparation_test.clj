;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.runner-preparation-test
  (:require [ai.miniforge.dag-executor.interface :as dag-exec]
            [ai.miniforge.llm.interface :as llm]
            [ai.miniforge.workflow.boundary.environment :as boundary]
            [ai.miniforge.workflow.governed-host-reads :as host-reads]
            [ai.miniforge.workflow.runner-environment :as environment]
            [ai.miniforge.workflow.runner-preparation :as preparation]
            [clojure.test :refer [deftest is testing]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pipeline
  [{:name :a :owned-input-keys #{:a/record}} {:name :b}])

(def ^{:stratum 0} workflow
  {:workflow/id :t :workflow/version "1.0.0" :workflow/pipeline [{:phase :done}]})

(defn- ^{:stratum 0} capsule-type
  "Drop-in for `dag-exec/executor-type`: the test executors are keywords."
  [executor]
  (get {::capsule :docker ::worktree :worktree} executor))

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

(def ^{:stratum 0} claude-reply
  "A buffered Claude call's output for a run that ended with \"ok\"."
  "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"ok\"}")

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} context-for
  "The initial context of a run in `mode` whose LLM client is `client`,
   with `extra` options (`resume-opts` for a restored run). A governed
   run's executor is ::capsule unless `extra` names another."
  ([mode client] (context-for mode client {}))
  ([mode client extra]
   (with-redefs [dag-exec/executor-type capsule-type]
     (preparation/build-initial-context
      workflow
      {:task "x"}
      (merge (cond-> {:execution-mode mode :llm-backend client}
               (= :governed mode) (assoc :executor ::capsule :environment-id "env-1"
                                         :worktree-path "/host/worktrees/task-1"
                                         :capsule-workdir "/capsule/checkout"))
             extra)
      (constantly nil)))))

(defn- ^{:stratum 1} recording-capsule
  "Run `f` with the executor's exec functions recording into `calls`;
   execute! answers with a claude reply, exec-argv with `true` as the
   runtime's exec argv, which the host starts. The context's capsule takes
   the functions when it is built, so `f` builds it."
  [calls f]
  (with-redefs [dag-exec/execute! (fn [executor env-id cmd _opts]
                                    (swap! calls conj [:execute! executor env-id cmd])
                                    {:ok? true :data {:stdout claude-reply :stderr "" :exit-code 0}})
                dag-exec/exec-argv (fn [executor env-id cmd _opts]
                                     (swap! calls conj [:exec-argv executor env-id cmd])
                                     {:ok? true :data {:argv ["sh" "-c" "true"]}})
                dag-exec/copy-to! (fn [executor env-id _local remote]
                                    (swap! calls conj [:copy-to! executor env-id remote])
                                    {:ok? true :data {}})]
    (f)))

(deftest ^{:stratum 1} a-fresh-run-drops-lifecycle-owned-input
  (is (= {:task "x"} (preparation/admit-input pipeline {:task "x" :a/record {:forged true}} {}))))

(deftest ^{:stratum 1} a-resume-keeps-its-checkpointed-input-whole
  (let [input {:task "x" :a/record {:phase :a}}]
    (is (= input (preparation/admit-input pipeline input {:resume-phase-results {:a {}}})))
    (is (= input (preparation/admit-input pipeline input {:resume-machine-snapshot {}})))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-governed-run-context-carries-a-capsule-client
  (let [client-of (fn [] (let [ctx (context-for :governed (counting-client (atom 0)))]
                           (is (identical? (:llm-backend ctx) (get-in ctx [:execution/opts :llm-backend])))
                           (:llm-backend ctx)))]
    (is (llm/client-governed? (client-of)))
    (testing "given a buffered call → it runs in the capsule's checkout through execute!"
      (let [calls (atom [])
            response (recording-capsule calls #(llm/complete (client-of) {:prompt "p"}))
            [_ executor env-id cmd] (last @calls)]
        (is (= "ok" (:content response)))
        (is (= [::capsule "env-1"] [executor env-id]))
        (is (= "/capsule/checkout" (nth cmd 4)) "the capsule's checkout, not the host worktree or the default")
        (is (some #{"claude"} cmd))))
    (testing "given a streaming call → the host runs only the executor's exec argv"
      (let [calls (atom [])]
        (recording-capsule calls #(llm/complete-stream (client-of) {:prompt "p" :empty-stream-fallback? false} identity))
        (is (= [:exec-argv ::capsule "env-1"] (take 3 (first (filter (comp #{:exec-argv} first) @calls)))))
        (is (not-any? (comp #{:execute!} first) @calls))))))

(deftest ^{:stratum 2} a-governed-run-context-carries-the-session-file-functions
  (let [ctx (context-for :governed (counting-client (atom 0)))]
    (is (identical? dag-exec/write-session-files! (:execution/write-session-files-fn ctx)))
    (is (identical? dag-exec/remove-session-files! (:execution/remove-session-files-fn ctx)))
    (is (identical? dag-exec/execute! (:execution/execute-fn ctx)))
    (is (not (contains? ctx :execution/exec-fn))))
  (let [ctx (context-for :local (counting-client (atom 0)))]
    (is (every? nil? ((juxt :execution/write-session-files-fn :execution/remove-session-files-fn
                            :execution/execute-fn) ctx)))))

(deftest ^{:stratum 2} the-guard-and-the-capsule-wiring-agree-on-a-governed-run
  (testing "a governed context has the capsule client, the executor's execute! and the mode, and the guard is on"
    (let [ctx (context-for :governed (counting-client (atom 0)))]
      (is (= [true true true true true]
             [(= :governed (:execution/mode ctx)) (llm/client-governed? (:llm-backend ctx))
              (some? (:execution/execute-fn ctx)) (host-reads/governed? ctx) (host-reads/capsule-wired? ctx)]))
      (is (nil? (host-reads/refusal {:config {:phase :plan}} ctx)) "its allowed phases run")))
  (testing "a local context has none of them, and the guard is off"
    (let [ctx (context-for :local (counting-client (atom 0)))]
      (is (= [false false false false false]
             [(= :governed (:execution/mode ctx)) (llm/client-governed? (:llm-backend ctx))
              (some? (:execution/execute-fn ctx)) (host-reads/governed? ctx) (host-reads/capsule-wired? ctx)]))))
  (testing "a governed run with no capsule gets no context at all"
    (is (= :invalid-input (:anomaly/type (context-for :local (counting-client (atom 0))
                                                      {:execution-mode :governed}))))))

(deftest ^{:stratum 2} a-governed-run-on-a-host-executor-is-refused
  (let [result (context-for :governed (counting-client (atom 0)) {:executor ::worktree})]
    (is (= :invalid-input (:anomaly/type result)))
    (is (= :worktree (get-in result [:anomaly/data :executor-type])))))

(deftest ^{:stratum 2} a-restored-governed-run-context-carries-a-capsule-client
  (let [calls (atom [])
        ctx (recording-capsule calls #(context-for :governed (counting-client (atom 0)) resume-opts))]
    (is (= (get-in resume-opts [:resume-machine-snapshot :execution/id]) (:execution/id ctx))
        "the context was restored from the snapshot")
    (is (llm/client-governed? (:llm-backend ctx)))
    (testing "given a buffered call → it runs in the capsule through execute!"
      (recording-capsule calls #(llm/complete (:llm-backend ctx) {:prompt "p"}))
      (is (= [:execute! ::capsule "env-1"] (take 3 (last @calls)))))))

(deftest ^{:stratum 2} a-local-run-context-keeps-its-client
  (let [client (counting-client (atom 0))]
    (is (identical? client (:llm-backend (context-for :local client))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.runner-preparation-test))
