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
            [clojure.test :refer [deftest is]]))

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

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-named-branch-is-the-run-s-base-test
  (is (= {:acquired-from "release" :opts {:branch "release" :branch-source :named} :asked []}
         (acquired-from {} {:branch "release"} {:branch "develop" :source :origin-head} nil)))
  (is (= {:acquired-from "release" :opts {:branch "release" :branch-source :named} :asked []}
         (acquired-from {:branch "release"} {} {:branch "develop" :source :origin-head} nil))
      "the input's branch, when the opts name none")
  (is (= {:acquired-from "release" :opts {:branch "release" :branch-source :named} :asked []}
         (acquired-from {} {:branch "release" :execution-mode :governed} nil {:base-branch "release"}))
      "a governed run's too"))

(deftest ^{:stratum 1} with-no-branch-named-the-run-starts-from-the-repository-s-default-test
  (is (= {:acquired-from "develop" :opts {:branch "develop" :branch-source :origin-head}
          :asked [["/repo" :local]]}
         (acquired-from {} {:repo-path "/repo" :execution-mode :local}
                        {:branch "develop" :source :origin-head} nil)))
  (is (= [["." :local]] (:asked (acquired-from {} {} {:branch "trunk" :source :current-branch} nil)))
      "the repository is the working directory when none is given")
  (is (= {:acquired-from nil :opts {:branch nil :branch-source nil} :asked [["/repo" :local]]}
         (acquired-from {} {:repo-path "/repo"} nil nil))
      "no default: no branch is passed, and the executor's own default applies"))

(deftest ^{:stratum 1} a-governed-run-with-no-branch-starts-from-the-remote-s-default-test
  (is (= {:acquired-from nil :opts {:branch "develop" :branch-source :remote-default} :asked []}
         (acquired-from {} {:repo-path "/repo" :execution-mode :governed}
                        {:branch "trunk" :source :origin-head} {:base-branch "develop"}))
      "no branch is passed, so the capsule clones the remote's default, and
       the run takes the branch the clone reports, not the host's refs")
  (is (= {:acquired-from nil :opts {:branch "trunk" :branch-source :origin-head}
          :asked [["/repo" :governed]]}
         (acquired-from {} {:repo-path "/repo" :execution-mode :governed}
                        {:branch "trunk" :source :origin-head} {}))
      "a capsule that cloned nothing reports no branch: the host's default"))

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
