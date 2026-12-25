;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.runner-preparation-test
  (:require [ai.miniforge.dag-executor.interface :as dag-exec]
            [ai.miniforge.llm.interface :as llm]
            [ai.miniforge.workflow.boundary.environment :as boundary]
            [ai.miniforge.workflow.default-branch :as default-branch]
            [ai.miniforge.workflow.runner-environment :as environment]
            [ai.miniforge.workflow.runner-preparation :as preparation]
            [clojure.test :refer [deftest is testing]]))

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

(defn- ^{:stratum 0} acquired-from
  "The branch preparation acquires from for INPUT and OPTS, the opts'
   :branch and :branch-source after it, and the repositories whose default
   was asked for, with that default stubbed as DEFAULT and the acquired
   environment's metadata as METADATA."
  [input opts default metadata]
  (let [asked (atom []) seen (atom nil)]
    (with-redefs [default-branch/resolve-default (fn [repo mode] (swap! asked conj [repo mode]) default)
                  environment/acquire-execution-environment!
                  (fn [_ config]
                    (reset! seen config)
                    {:executor :fixture :environment-id "env" :environment-metadata metadata})]
      (let [[_ opts'] (preparation/acquire-environment {:workflow/id :test} input opts)]
        {:acquired-from (:branch @seen) :opts (select-keys opts' [:branch :branch-source])
         :asked @asked}))))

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

(deftest ^{:stratum 0} test-a-lookup-that-throws-after-acquisition-releases-the-environment
  (testing "given a capsule that cloned nothing and an interrupted default lookup →
            the capsule and its host worktree are released, then the interrupt propagates"
    (let [released (atom [])
          acquired {:executor :capsule :environment-id "env"
                    :worktree-executor :worktree :worktree-environment-id "wt"
                    :environment-metadata {}}]
      (with-redefs [environment/acquire-execution-environment! (constantly acquired)
                    default-branch/resolve-default (fn [_ _] (throw (InterruptedException. "stopped")))
                    dag-exec/release-environment! (fn [executor id] (swap! released conj [executor id]) {:ok? true})]
        (is (thrown? InterruptedException
                     (preparation/acquire-environment {:workflow/id :test} {}
                                                      {:repo-path "/repo" :execution-mode :governed})))
        (is (= [[:capsule "env"] [:worktree "wt"]] @released))
        (Thread/interrupted)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-named-branch-is-the-run-s-base
  (testing "given the opts' branch → it, and no default is asked for"
    (is (= {:acquired-from "release" :opts {:branch "release" :branch-source :named} :asked []}
           (acquired-from {} {:branch "release"} {:branch "develop" :source :origin-head} nil))))
  (testing "given the input's branch and none in the opts → the input's"
    (is (= {:acquired-from "release" :opts {:branch "release" :branch-source :named} :asked []}
           (acquired-from {:branch "release"} {} {:branch "develop" :source :origin-head} nil))))
  (testing "given a governed run's branch → it, whatever the clone reports"
    (is (= {:acquired-from "release" :opts {:branch "release" :branch-source :named} :asked []}
           (acquired-from {} {:branch "release" :execution-mode :governed} nil {:base-branch "release"})))))

(deftest ^{:stratum 1} test-a-resume-starts-from-its-workspace-s-branch
  (testing "given a local resume → its workspace's branch, which acquisition uses, not the host's default"
    (is (= {:acquired-from "task-7" :opts {:branch "task-7" :branch-source :resume} :asked []}
           (acquired-from {} {:repo-path "/repo" :resume-workspace {:branch "task-7"}}
                          {:branch "develop" :source :origin-head} nil))))
  (testing "given a governed resume and a named branch → the workspace's branch, not :remote-default or :named"
    (is (= {:acquired-from "task-7" :opts {:branch "task-7" :branch-source :resume} :asked []}
           (acquired-from {} {:execution-mode :governed :branch "release" :resume-workspace {:branch "task-7"}}
                          nil {:base-branch "task-7"})))))

(deftest ^{:stratum 1} test-with-no-branch-named-the-run-starts-from-the-repository-s-default
  (testing "given a local run in /repo → its default"
    (is (= {:acquired-from "develop" :opts {:branch "develop" :branch-source :origin-head}
            :asked [["/repo" :local]]}
           (acquired-from {} {:repo-path "/repo" :execution-mode :local}
                          {:branch "develop" :source :origin-head} nil))))
  (testing "given no repository path → the working directory's default"
    (is (= [["." :local]] (:asked (acquired-from {} {} {:branch "trunk" :source :current-branch} nil)))))
  (testing "given no default → no branch is passed, and the executor's own default applies"
    (is (= {:acquired-from nil :opts {:branch nil :branch-source nil} :asked [["/repo" :local]]}
           (acquired-from {} {:repo-path "/repo"} nil nil)))))

(deftest ^{:stratum 1} test-a-governed-run-with-no-branch-starts-from-the-remote-s-default
  (testing "given a clone that reports develop → no branch is passed, and the run
            takes develop, not the host's refs"
    (is (= {:acquired-from nil :opts {:branch "develop" :branch-source :remote-default} :asked []}
           (acquired-from {} {:repo-path "/repo" :execution-mode :governed}
                          {:branch "trunk" :source :origin-head} {:base-branch "develop"}))))
  (testing "given a capsule that cloned nothing → the host's default"
    (is (= {:acquired-from nil :opts {:branch "trunk" :branch-source :origin-head}
            :asked [["/repo" :governed]]}
           (acquired-from {} {:repo-path "/repo" :execution-mode :governed}
                          {:branch "trunk" :source :origin-head} {})))))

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
