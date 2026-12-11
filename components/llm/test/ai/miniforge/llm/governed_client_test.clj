;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.llm.governed-client-test
  "A governed client starts no agent CLI as a host process (N11 §6.1).
   Every host start goes through `agent-processes/start!`; the tests
   replace it with a recorder that throws before anything runs, so a
   call that reaches it shows in the record and starts nothing."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.llm.protocols.impl.llm-client.agent-processes :as agent-processes]
   [ai.miniforge.llm.protocols.impl.llm-client.completion :as completion]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} cli-backends
  "One streaming backend that takes its prompt in argv, one that takes it
   on stdin, and one that does not stream."
  [:claude :codex :cursor])

(def ^{:stratum 0} refused-subtype :anomalies.llm/host-exec-refused)

(defn- ^{:stratum 0} call!
  "Run `kind` (:complete or :stream) on `client`. Returns the response, or
   ::host-start-reached when the call reached a host process start."
  [client kind]
  (try
    (case kind
      :complete (llm/complete client {:prompt "p"})
      :stream   (llm/complete-stream client {:prompt "p"} (fn [_chunk] nil)))
    (catch clojure.lang.ExceptionInfo e
      (if (::host-start (ex-data e)) ::host-start-reached (throw e)))))

(defn- ^{:stratum 0} recording-start
  "A stand-in for `agent-processes/start!` that records the command and
   throws instead of starting it."
  [starts]
  (fn [^ProcessBuilder builder]
    (swap! starts conj (vec (.command builder)))
    (throw (ex-info "host start reached" {::host-start true}))))

(defn- ^{:stratum 0} capsule-client
  "A governed claude client whose capture exec function runs in a task
   capsule; `executed` records each command the capsule runs."
  [executed]
  (let [execute! (fn [_executor _env-id cmd _opts]
                   (swap! executed conj cmd)
                   {:data {:stdout (completion/mock-claude-output "ok" 0) :stderr "" :exit-code 0}})]
    (llm/governed-client
     (llm/create-client {:backend :claude
                         :exec-fn (llm/capsule-exec-fn execute! ::executor "env-1" "/workspace")}))))

(deftest ^{:stratum 0} test-the-mark
  (testing "given a client → the mark is on it and on a client derived with assoc-in"
    (let [governed (llm/governed-client (llm/create-client {:backend :claude}))]
      (is (llm/client-governed? governed))
      (is (llm/client-governed? (llm/client-with-model governed "claude-sonnet-4-6")))
      (is (not (llm/client-governed? (llm/create-client {:backend :claude}))))))
  (testing "given nil or a value that is not a map → returned unchanged"
    (is (nil? (llm/governed-client nil)))
    (is (= ::custom (llm/governed-client ::custom)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} refused? [response]
  (= refused-subtype (get-in response [:anomaly :anomaly/subtype])))

(defn- ^{:stratum 1} run-recorded
  "Run `kind` on `client` with host starts recorded:
   {:response r :starts [cmd ...]}."
  [client kind]
  (let [starts (atom [])]
    (with-redefs [agent-processes/start! (recording-start starts)]
      {:response (call! client kind) :starts @starts})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-governed-cli-calls-start-no-host-process
  (doseq [backend cli-backends
          kind [:complete :stream]]
    (testing (str "given a governed " (name backend) " client, " (name kind) " → refused, nothing started")
      (let [{:keys [response starts]} (run-recorded (llm/governed-client (llm/create-client {:backend backend}))
                                                    kind)]
        (is (empty? starts))
        (is (false? (:success response)))
        (is (refused? response))
        (is (= :unauthorized (get-in response [:anomaly :anomaly/type])))
        (is (= "host_exec_refused" (get-in response [:error :type])))))))

(deftest ^{:stratum 2} test-local-cli-calls-still-start-the-host-cli
  (doseq [backend cli-backends
          kind [:complete :stream]]
    (testing (str "given a local " (name backend) " client, " (name kind) " → the host CLI starts")
      (let [{:keys [response starts]} (run-recorded (llm/create-client {:backend backend}) kind)]
        (is (= ::host-start-reached response))
        (is (= (get-in llm/backends [backend :cmd]) (ffirst starts)))))))

(deftest ^{:stratum 2} test-a-capsule-exec-function-runs-a-governed-call
  (testing "given a governed client whose exec function runs in the capsule → the capsule runs the call"
    (let [executed (atom [])
          {:keys [response starts]} (run-recorded (capsule-client executed) :complete)]
      (is (true? (:success response)))
      (is (= "ok" (:content response)))
      (is (= "claude" (ffirst @executed)))
      (is (empty? starts))))
  (testing "given the same client streaming → refused: its stream exec function is the host one"
    (let [executed (atom [])
          {:keys [response starts]} (run-recorded (capsule-client executed) :stream)]
      (is (refused? response))
      (is (empty? @executed))
      (is (empty? starts)))))

(deftest ^{:stratum 2} test-a-refused-call-adds-nothing-to-the-usage-ledger
  (testing "given a governed client with a ledger → a refused call is not counted"
    (let [ledger (llm/create-usage-ledger)
          client (llm/governed-client (llm/create-client {:backend :claude :usage-ledger ledger}))]
      (run-recorded client :complete)
      (run-recorded client :stream)
      (is (zero? (:calls (llm/usage-totals ledger)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.llm.governed-client-test)
  :leave-this-here)
