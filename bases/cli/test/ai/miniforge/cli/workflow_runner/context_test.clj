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
(ns ai.miniforge.cli.workflow-runner.context-test
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.worktree :as worktree]
   [ai.miniforge.cli.config :as config]
   [ai.miniforge.cli.workflow-runner.context :as sut]
   [ai.miniforge.cli.workflow-runner.context-git :as context-git]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.tenancy.interface :as tenancy]
   [ai.miniforge.workflow.context :as workflow-context]
   [ai.miniforge.workflow.execution-dag :as execution-dag]
   [ai.miniforge.phase-software-factory.release-publish :as release-publish]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private git-info-by-dir
  "What a stubbed `get-git-info` reports per directory. The branches and
   commits differ, so a lookup in the wrong directory shows."
  {"/tmp/spec-repo/work" {:git-branch "spec-branch" :git-commit "5pec000"}
   "/tmp/cwd-repo"       {:git-branch "cwd-branch" :git-commit "c0d0000"}})

(deftest ^{:stratum 0} create-workflow-context-prefers-explicit-execution-worktree-test
  (testing "execution-opts worktree-path overrides discovered repo root"
    (with-redefs [worktree/worktree-root (constantly "/tmp/repo-root")
                  es/create-streaming-callback (fn [& _] nil)
                  es/workflow-started (fn [& _] {})
                  es/publish! (fn [& _] nil)]
      (let [context (sut/create-workflow-context
                     {:callbacks {}
                      :event-stream :stream
                      :workflow-id (random-uuid)
                      :workflow-type :canonical-sdlc
                      :workflow-version "1.0.0"
                      :source-dir "/tmp/repo-root/work"
                      :execution-opts {:worktree-path "/tmp/execution-worktree"}})]
        (is (= "/tmp/execution-worktree" (:worktree-path context)))
        (is (= "/tmp/repo-root" (:source-root context)))
        (is (not (contains? context :execution/opts)))))))

(deftest ^{:stratum 0} prepare-only-options-reach-release-and-disable-child-publication-test
  (with-redefs [worktree/worktree-root (constantly "/tmp/repo-root")
                es/create-streaming-callback (fn [& _] nil)
                es/workflow-started (fn [& _] {})
                es/publish! (fn [& _] nil)]
    (let [options (sut/create-workflow-context
                   {:callbacks {} :event-stream :stream :workflow-id (random-uuid)
                    :workflow-type :canonical-sdlc :workflow-version "1.0.0"
                    :execution-opts {:create-pr? false :disable-dag-execution true
                                     :release/base-branch "main"}})
          context (workflow-context/create-context
                    {:workflow/id :test :workflow/pipeline []} {} options)
          publication (release-publish/build-publish-context context {} nil)]
      (is (false? (:create-pr? publication)))
      (is (= "main" (:base-branch publication)))
      (is (= :disabled (execution-dag/dag-skip-reason :plan {} context))))))

(deftest ^{:stratum 0} create-workflow-context-falls-back-to-discovered-worktree-test
  (testing "repo root is used only when no explicit execution worktree is present"
    (with-redefs [worktree/worktree-root (constantly "/tmp/repo-root")
                  es/create-streaming-callback (fn [& _] nil)
                  es/workflow-started (fn [& _] {})
                  es/publish! (fn [& _] nil)]
      (let [context (sut/create-workflow-context
                     {:callbacks {}
                      :event-stream :stream
                      :workflow-id (random-uuid)
                      :workflow-type :canonical-sdlc
                      :workflow-version "1.0.0"})]
        (is (= "/tmp/repo-root" (:worktree-path context)))
        (is (= "/tmp/repo-root" (:source-root context)))))))

(defn- ^{:stratum 0} context-with-config
  "Build a workflow context with `cfg` standing in for the user config."
  ([cfg] (context-with-config cfg false))
  ([cfg quiet]
   (with-redefs [config/load-config (constantly cfg)
                 worktree/worktree-root (constantly "/tmp/repo-root")
                 es/create-streaming-callback (fn [& _] nil)
                 es/workflow-started (fn [& _] {})
                 es/publish! (fn [& _] nil)]
     (sut/create-workflow-context
      {:callbacks {}
       :event-stream :stream
       :workflow-id (random-uuid)
       :workflow-type :canonical-sdlc
       :workflow-version "1.0.0"
       :quiet quiet}))))

(deftest ^{:stratum 0} an-explicit-acting-context-is-not-overridden-test
  ;; A future non-CLI boundary (MCP, daemon) resolves its own identity
  ;; and passes it in. This one must not re-resolve over the top of it —
  ;; that would be the second answer the design exists to prevent.
  (let [supplied (tenancy/establish-acting
                  (tenancy/resolve-operator {:tenancy {:operator-name "someone-else"}})
                  (java.time.Instant/parse "2026-08-01T00:00:00Z"))]
    (with-redefs [config/load-config (constantly {:tenancy {:operator-name "chris"}})
                  worktree/worktree-root (constantly "/tmp/repo-root")
                  es/create-streaming-callback (fn [& _] nil)
                  es/workflow-started (fn [& _] {})
                  es/publish! (fn [& _] nil)]
      (let [context (sut/create-workflow-context
                     {:callbacks {}
                      :event-stream :stream
                      :workflow-id (random-uuid)
                      :workflow-type :canonical-sdlc
                      :workflow-version "1.0.0"
                      :acting supplied})]
        (is (= supplied (:acting context)))))))

(deftest ^{:stratum 0} an-unknown-backend-stops-the-run-test
  (testing "a mistyped --backend throws, naming it and the known backends, instead of returning no client"
    (let [error (try (sut/create-llm-client nil nil true :opnecode) nil
                     (catch Exception e e))]
      (is (some? error))
      (is (str/includes? (ex-message error) ":opnecode"))
      (is (str/includes? (ex-message error) "opencode")))))

(deftest ^{:stratum 0} a-removed-backend-stops-the-run-test
  (testing "a config, spec or --backend that still names cursor stops the run with the reason and the backends to use instead"
    (with-redefs [config/load-config (constantly {:llm {:backend :cursor}})]
      (doseq [error [(try (sut/create-llm-client nil nil true) nil (catch Exception e e))
                     (try (sut/create-llm-client nil {:spec/llm-backend :cursor} true) nil (catch Exception e e))
                     (try (sut/create-llm-client nil nil true :cursor) nil (catch Exception e e))]]
        (is (= {:anomaly/type :invalid-input :anomaly/data {:backend :cursor}}
               (select-keys (ex-data error) [:anomaly/type :anomaly/data])))
        (is (str/starts-with? (:anomaly/message (ex-data error)) (:cursor llm/removed-backends)))
        (is (str/includes? (ex-message error) "claude, codex"))
        (is (str/includes? (ex-message error) "config backend <name>"))))))

(deftest ^{:stratum 0} a-backend-symbol-in-config-still-resolves-test
  (testing "llm.backend written as a symbol by an older `config set` still selects that backend"
    (with-redefs [config/load-config (constantly {:llm {:backend 'opencode}})]
      (is (= :opencode (llm/client-backend (sut/create-llm-client nil nil true)))))))

(deftest ^{:stratum 0} configured-model-reaches-the-backend-preflight-client-test
  (let [model "openrouter/openai/gpt-6.1-terra"]
    (with-redefs [config/load-config (constantly {:llm {:backend :opencode :model model}})]
      (let [client (sut/create-llm-client nil nil true)
            args ((get-in llm/backends [:opencode :args-fn]) {:prompt "OK" :model (llm/client-model client)})]
        (is (= model (llm/client-model client)))
        (is (some #{["--model" model]} (partition 2 1 args)))))))

(deftest ^{:stratum 0} explicit-session-identity-survives-runtime-decoration-test
  (let [id (random-uuid)]
    (with-redefs [worktree/worktree-root (constantly "/tmp/repo-root")
                  context-git/get-git-info (constantly nil)]
      (is (= id (get-in (sut/decorate-spec-with-runtime-context {} {:session-id id})
                         [:spec/metadata :session-id])))
      (is (uuid? (get-in (sut/decorate-spec-with-runtime-context {} {:session-id nil})
                         [:spec/metadata :session-id])))
      (is (= {:id "attempt"} (get-in (sut/decorate-spec-with-runtime-context
                                      {:spec/metadata {:catalog/attempt {:id "attempt"}}} {:session-id id})
                                     [:spec/metadata :catalog/attempt]))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} decorate-spec-reads-git-info-from-the-spec-source-dir-test
  (with-redefs [worktree/worktree-root (constantly "/tmp/cwd-repo")
                context-git/get-git-info git-info-by-dir]
    (testing "given a spec with a source dir → that repository's branch and commit"
      (let [spec-context (:spec/context (sut/decorate-spec-with-runtime-context
                                         {:spec/source-dir "/tmp/spec-repo/work"} {}))]
        (is (= "spec-branch" (:git-branch spec-context)))
        (is (= "5pec000" (:git-commit spec-context)))
        (is (= "/tmp/cwd-repo" (:cwd spec-context)) "the working directory is still reported as :cwd")))
    (testing "given a spec with no source dir → the working directory's branch and commit"
      (let [spec-context (:spec/context (sut/decorate-spec-with-runtime-context {} {}))]
        (is (= "cwd-branch" (:git-branch spec-context)))
        (is (= "c0d0000" (:git-commit spec-context)))))))

(deftest ^{:stratum 1} a-configured-operator-reaches-the-run-test
  ;; The boundary resolves once and puts the answer where create-context
  ;; will lift it onto :execution/acting.
  (let [context (context-with-config {:tenancy {:operator-name "chris"}})
        acting (:acting context)]
    (is (tenancy/valid-acting? acting))
    (is (= (get-in (tenancy/resolve-operator {:tenancy {:operator-name "chris"}})
                   [:identity/tenant :tenant/id])
           (:acting/tenant-id acting))
        "the tenant is the configured operator's, not a fresh one")))

(deftest ^{:stratum 1} no-configured-operator-attaches-nothing-test
  ;; Ariadne 3b attaches when configured and does NOT require. Nothing
  ;; configures an operator yet, so requiring one here would fail every
  ;; run in existence. The refusal lands in 3c, where records get owners
  ;; and an absent identity has something real to protect.
  ;; A blank name is a MISCONFIGURATION, not an absence — it warns, and
  ;; it belongs in the test below that captures output.
  (doseq [cfg [{} {:tenancy {}} {:tenancy {:operator-name nil}}]]
    (let [context (context-with-config cfg)]
      (is (nil? (:acting context))
          (str "no operator configured must attach nothing, given " (pr-str cfg)))
      (is (not (contains? context :acting))
          "and must not leave a nil :acting key for a later reader to trust")))
  (testing "the run still proceeds — the context is otherwise intact"
    (is (= "/tmp/repo-root" (:worktree-path (context-with-config {}))))))

(deftest ^{:stratum 1} a-misconfigured-operator-is-visible-not-silent-test
  ;; Configured-and-wrong is not the same as not-configured. Swallowing
  ;; both would leave the run unowned while the operator believed they
  ;; had set an identity, and the resolver's distinct refusal causes
  ;; would be unobservable.
  (doseq [bad [42 {:a 1} [1 2] "  "]]
    (let [out (java.io.StringWriter.)
          context (binding [*out* out] (context-with-config {:tenancy {:operator-name bad}}))]
      (is (nil? (:acting context))
          (str "a misconfigured operator still attaches nothing, given " (pr-str bad)))
      (is (re-find #"(?i)warning" (str out))
          (str "but it must say so, given " (pr-str bad)))))
  (testing "while a merely absent operator stays quiet — that is the expected state today"
    (let [out (java.io.StringWriter.)]
      (binding [*out* out] (context-with-config {}))
      (is (not (re-find #"(?i)warning" (str out)))))))

(deftest ^{:stratum 1} quiet-suppresses-the-misconfiguration-warning-test
  ;; A --quiet run that still prints is a run whose output cannot be
  ;; piped. Every other diagnostic on this path respects the flag.
  (let [out (java.io.StringWriter.)
        context (binding [*out* out]
                  (context-with-config {:tenancy {:operator-name 42}} true))]
    (is (nil? (:acting context)) "still attaches nothing")
    (is (= "" (str out)) "and says nothing when asked to be quiet")))

(deftest ^{:stratum 1} required-operator-refuses-to-start-unowned-test
  (testing "given [:tenancy :require-operator?] and no operator → the run never starts"
    (let [error (try (context-with-config {:tenancy {:require-operator? true}})
                     nil
                     (catch Exception e e))]
      (is (some? error))
      (is (str/includes? (str (ex-message error)) ":require-operator?"))))
  (testing "given the flag and a misconfigured operator → also refused"
    (is (thrown? Exception
                 (context-with-config {:tenancy {:require-operator? true
                                                 :operator-name "  "}}))))
  (testing "given the flag and an operator → the run carries it and the flag"
    (let [context (context-with-config {:tenancy {:require-operator? true
                                                  :operator-name "alex"}})]
      (is (tenancy/valid-acting? (:acting context)))
      (is (true? (:require-operator? context))))))
