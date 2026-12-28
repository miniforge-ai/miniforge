;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.cli.workflow-runner.governed-client-test
  "A governed spec run's LLM clients are marked governed, so none of
   their calls starts the agent CLI on the host (N11 §6.1), and the
   backend preflight does not start it either."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.automation-edge-correlator.interface :as correlator]
   [ai.miniforge.cli.workflow-runner :as workflow-runner]
   [ai.miniforge.cli.workflow-runner.context :as sut]
   [ai.miniforge.cli.workflow-runner.execution :as execution]
   [ai.miniforge.cli.workflow-runner.gc-hooks :as gc-hooks]
   [ai.miniforge.cli.workflow-runner.paths :as paths]
   [ai.miniforge.cli.workflow-runner.preflight :as preflight]
   [ai.miniforge.cli.workflow-runner.preflight-probe :as probe]
   [ai.miniforge.cli.workflow-runner.process :as process]
   [ai.miniforge.cli.workflow-runner.sandbox :as sandbox]
   [ai.miniforge.cli.workflow-runner.setup :as setup]
   [ai.miniforge.config.interface :as config-interface]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.supervisory-state.interface :as supervisory]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} spec-run-clients
  "The client a run of `spec` in `mode`, whose repository to clone is
   `repo-url`, hands to workflow selection and the client it puts in the
   workflow context, in that order. The run stops once the context is being
   built, which is before the backend preflight."
  [mode spec repo-url]
  (let [clients (atom [])
        stream (es/create-event-stream {:sinks []})]
    (with-redefs [config-interface/user-config-requires-governed? (constantly false)
                  gc-hooks/run-gc-pass-best-effort! (fn [& _] nil)
                  setup/resolve-workflow-interface (fn [] {})
                  sut/create-llm-client (fn [& _] (llm/create-client {:backend :claude}))
                  setup/select-workflow-type (fn [_spec client _quiet]
                                               (swap! clients conj client)
                                               :quick-fix)
                  sut/create-workflow-context (fn [opts]
                                                (swap! clients conj (:llm-client opts))
                                                (throw (ex-info "stop" {::stop true})))
                  setup/load-or-create-workflow (constantly {:workflow/id :quick-fix})
                  sut/decorate-spec-with-runtime-context (fn [spec _opts] spec)
                  sandbox/infer-repo-url (constantly repo-url)
                  sandbox/infer-branch (constantly nil)
                  sut/spec->workflow-input (constantly {})
                  execution/create-artifact-store (constantly nil)
                  es/create-event-stream (fn [& _] stream)
                  supervisory/attach! (constantly nil)
                  correlator/attach! (constantly nil)
                  setup/governed-workflow-id (fn [& _] (random-uuid))]
      (try
        (workflow-runner/run-workflow-from-spec! (assoc spec :spec/title "t") {:execution-mode mode :quiet true})
        (catch clojure.lang.ExceptionInfo e
          (when-not (::stop (ex-data e)) (throw e)))))
    @clients))

(defn- ^{:stratum 0} preflight-host-calls
  "How many host CLI lookups, version reads and probes the backend
   preflight makes for `client`."
  [client]
  (let [calls (atom 0)
        count! (fn [result] (fn [& _] (swap! calls inc) result))]
    (with-redefs [paths/resolve-cli-command-path (count! "/opt/bin/claude")
                  probe/read-cli-version (count! {:success true :version "2.1.126"})
                  process/run-cli-command
                  (count! {:out "{\"type\":\"result\",\"subtype\":\"success\",\"result\":\"{\\\"ok\\\":true}\"}"
                           :err "" :exit 0})]
      (with-out-str
        (preflight/run-backend-preflight! true client {:worktree-path "/tmp/runtime-worktree"})))
    @calls))

(deftest ^{:stratum 0} test-client-for-mode
  (let [client (llm/create-client {:backend :claude})]
    (testing "given governed mode → the client is marked"
      (is (llm/client-governed? (sut/client-for-mode :governed client))))
    (testing "given local mode → the client is returned unchanged"
      (is (identical? client (sut/client-for-mode :local client))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} refusal-with-nothing-to-clone
  "The message a run of `spec` in `mode` is refused with when its repository
   has no URL to clone; nil when it reaches its context."
  [mode spec]
  (try+ (spec-run-clients mode spec nil)
        nil
        (catch [:anomaly/category :anomalies/incorrect] {:anomaly/keys [message]}
          message)))

(deftest ^{:stratum 1} test-a-spec-run-marks-its-clients-by-mode
  (testing "given a governed spec run → the selection and run clients are marked"
    (let [clients (spec-run-clients :governed {} "https://github.com/o/r.git")]
      (is (= 2 (count clients)))
      (is (every? llm/client-governed? clients))))
  (testing "given a local spec run → neither is marked"
    (let [clients (spec-run-clients :local {} nil)]
      (is (= 2 (count clients)))
      (is (not-any? llm/client-governed? clients)))))

(deftest ^{:stratum 1} test-the-preflight-skips-a-governed-client
  (testing "given a governed client → no host CLI lookup, version read or probe"
    (is (zero? (preflight-host-calls (llm/governed-client (llm/mock-client {:output "{\"ok\":true}"}))))))
  (testing "given a local client → the preflight checks the host CLI"
    (is (pos? (preflight-host-calls (llm/mock-client {:output "{\"ok\":true}"}))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-container-run-with-nothing-to-clone-is-refused
  (testing "given a governed run with no repository to clone → refused before its context is built"
    (is (str/includes? (str (refusal-with-nothing-to-clone :governed {})) ":spec/repo-url")))
  (testing "given a sandboxed one → refused there too, so a failing preflight cannot hide the reason"
    (is (str/includes? (str (refusal-with-nothing-to-clone :local {:spec/sandbox true})) ":spec/repo-url")))
  (testing "given a local run, which clones nothing → it goes on"
    (is (nil? (refusal-with-nothing-to-clone :local {})))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.cli.workflow-runner.governed-client-test)
  :leave-this-here)
