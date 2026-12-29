;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.cli.workflow-runner.host-only-paths-test
  "A plan or DAG file run, a resume and a chain run their agents only in a
   host worktree. Each refuses a governed run before it creates an LLM
   client, instead of running that run's agents on the host."
  (:require
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.main.commands.plan-executor :as plan-executor]
   [ai.miniforge.cli.main.commands.resume :as resume]
   [ai.miniforge.cli.main.commands.run :as run]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.workflow-runner.chain :as chain]
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.cli.workflow-runner.execution-mode :as sut]
   [ai.miniforge.config.interface :as config-interface]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} message-key :workflow-runner/governed-plan-unsupported)

(defn- ^{:stratum 0} refusal-category
  "The anomaly category `f` throws, or nil when it returns."
  [f]
  (try (f) nil
       (catch clojure.lang.ExceptionInfo e (:anomaly/category (ex-data e)))))

(defn- ^{:stratum 0} run-plan-file
  "Run `mf run <plan file>` with `opts`, the config requiring governed
   execution when `required?`. Returns {:exit code :plans n :err stderr}:
   the exit code and how many plans reached the executor, which creates
   the plan's LLM client."
  [required? opts]
  (let [dir     (fs/create-temp-dir)
        spec    (str (fs/path dir "plan.edn"))
        code    (atom :no-exit)
        plans   (atom 0)
        err     (java.io.StringWriter.)]
    (spit spec (pr-str {:plan/id "p" :plan/tasks []}))
    (try
      (with-redefs [config-interface/user-config-requires-governed? (constantly required?)
                    shared/exit! (fn [c] (swap! code #(if (= :no-exit %) c %)) nil)
                    plan-executor/execute-plan (fn [& _] (swap! plans inc) {:success? true})]
        (binding [*out* (java.io.StringWriter.) *err* err]
          (run/run-cmd (assoc opts :spec spec))))
      (finally (fs/delete-tree dir)))
    {:exit @code :plans @plans :err (str err)}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} refused-before-a-client
  "{:category c :clients n}: the anomaly category `f` throws, with the
   config requiring governed execution when `required?`, and how many LLM
   clients it created before."
  [required? f]
  (let [clients (atom 0)]
    (with-redefs [config-interface/user-config-requires-governed? (constantly required?)
                  context/create-llm-client (fn [& _] (swap! clients inc) nil)]
      {:category (refusal-category f) :clients @clients})))

(deftest ^{:stratum 1} test-a-host-only-path-refuses-a-governed-mode
  (with-redefs [config-interface/user-config-requires-governed? (constantly false)]
    (testing "given no mode → :local"
      (is (= :local (sut/allowed-mode! {} message-key))))
    (testing "given --execution-mode governed → refused as unsupported"
      (is (= :anomalies/unsupported
             (refusal-category #(sut/allowed-mode! {:execution-mode "governed"} message-key)))))
    (testing "given --execution-mode governed and no host-only message → :governed, as before"
      (is (= :governed (sut/allowed-mode! {:execution-mode "governed"})))))
  (with-redefs [config-interface/user-config-requires-governed? (constantly true)]
    (testing "given a config that requires governed → refused as unsupported"
      (is (= :anomalies/unsupported (refusal-category #(sut/allowed-mode! {} message-key)))))
    (testing "given that config and an explicit local mode → forbidden, as before"
      (is (= :anomalies/forbidden
             (refusal-category #(sut/allowed-mode! {:execution-mode :local} message-key)))))))

(deftest ^{:stratum 1} test-a-governed-plan-file-run-is-refused
  (testing "given a plan file run with --execution-mode governed → exit 1, the plan never runs"
    (let [{:keys [exit plans err]} (run-plan-file false {:execution-mode "governed"})]
      (is (= [1 0] [exit plans]))
      (is (str/includes? err (messages/t message-key)))))
  (testing "given a plan file run under a config that requires governed → refused the same way"
    (is (= [1 0] ((juxt :exit :plans) (run-plan-file true {})))))
  (testing "given a local plan file run → the plan runs"
    (is (= [:no-exit 1] ((juxt :exit :plans) (run-plan-file false {})))))
  (testing "given a plan file run with --max-time → exit 1, the plan never runs, and the
            refusal says a plan run has no time limit"
    (let [{:keys [exit plans err]} (run-plan-file false {:max-time "90m"})]
      (is (= [1 0] [exit plans]))
      (is (str/includes? err (messages/t :run/max-time-plan {:value "90m"}))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-resume-and-chain-refuse-a-governed-run
  (let [refused {:category :anomalies/unsupported :clients 0}]
    (testing "given a resume with --execution-mode governed → refused before a client"
      (is (= refused (refused-before-a-client
                      false #(resume/resume-workflow (str (random-uuid))
                                                     {:execution-mode "governed" :quiet true})))))
    (testing "given a chain under a config that requires governed → refused before a client"
      (is (= refused (refused-before-a-client true #(chain/run-chain! :c {:quiet true})))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.cli.workflow-runner.host-only-paths-test)
  :leave-this-here)
