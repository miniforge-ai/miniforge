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
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.llm.messages :as msg]
   [ai.miniforge.llm.protocols.impl.llm-client :as llm-client]
   [ai.miniforge.llm.protocols.impl.llm-client.capsule-exec :as capsule-exec]
   [ai.miniforge.llm.protocols.impl.llm-client.agent-processes :as agent-processes]
   [ai.miniforge.llm.protocols.impl.llm-client.completion :as completion]
   [ai.miniforge.llm.protocols.impl.llm-client.governed :as governed]
   [ai.miniforge.llm.protocols.impl.llm-client.system-prompt :as system-prompt]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} every-cli-backend
  "Every backend that runs an agent CLI: all but the HTTP ones."
  (->> llm/backends (remove (fn [[_ config]] (= "http" (:cmd config)))) keys sort vec))

(defn- ^{:stratum 0} call!
  "Run `kind` (:complete or :stream) of `request` on `client`: the response,
   or ::host-start-reached when the call reached a host process start."
  [client kind request]
  (try
    (case kind
      :complete (llm/complete client request)
      :stream   (llm/complete-stream client request (fn [_chunk] nil)))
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
  "A governed `backend` client whose `exec-key` exec function (default the
   capture one) runs in a capsule, recording each command in `executed`."
  ([executed backend] (capsule-client executed backend :exec-fn))
  ([executed backend exec-key]
   (let [execute! (fn [_executor _env-id cmd _opts]
                    (swap! executed conj cmd)
                    {:ok? true :data {:stdout (completion/mock-claude-output "ok" 0) :stderr "" :exit-code 0}})]
     (llm/governed-client
      (llm/create-client {:backend backend
                          exec-key (capsule-exec/capsule-exec-fn {:execute! execute! :copy-to! (fn [& _] {:ok? true})
                                                                  :executor ::executor :env-id "env-1"
                                                                  :workdir "/workspace"})})))))

(deftest ^{:stratum 0} test-an-http-backend-is-not-refused
  (testing "given a governed HTTP backend client → no refusal: it starts no process"
    (doseq [streaming? [false true]]
      (is (nil? (governed/host-exec-refusal
                 (llm/governed-client (llm/create-client {:backend :anthropic-api}))
                 streaming?))))))

(deftest ^{:stratum 0} test-the-mark
  (testing "given a client → the mark is on it and on a client derived with assoc-in"
    (let [governed (llm/governed-client (llm/create-client {:backend :claude}))]
      (is (llm/client-governed? governed))
      (is (llm/client-governed? (llm/client-with-model governed "claude-sonnet-4-6")))
      (is (not (llm/client-governed? (llm/create-client {:backend :claude}))))))
  (testing "given nil or a value that is not a map → returned unchanged"
    (is (nil? (llm/governed-client nil)))
    (is (= ::custom (llm/governed-client ::custom)))))

(defn- ^{:stratum 0} refused? [response]
  (= :anomalies.llm/host-exec-refused (get-in response [:anomaly :anomaly/subtype])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-recorded
  "Run `kind` of `request` (default: a bare prompt) on `client` with host
   starts recorded: {:response r :starts [cmd ...]}."
  ([client kind] (run-recorded client kind {:prompt "p"}))
  ([client kind request]
   (let [starts (atom [])]
     (with-redefs [agent-processes/start! (recording-start starts)]
       {:response (call! client kind request) :starts @starts}))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-governed-cli-calls-start-no-host-process
  (doseq [backend every-cli-backend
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
  (with-redefs [config/user-config-requires-governed? (constantly false)]
    (doseq [backend every-cli-backend
            kind [:complete :stream]]
      (testing (str "given a local " (name backend) " client, " (name kind) " → the host CLI starts")
        (let [{:keys [response starts]} (run-recorded (llm/create-client {:backend backend}) kind)]
          (is (= ::host-start-reached response))
          (is (= (get-in llm/backends [backend :cmd]) (ffirst starts))))))))

(deftest ^{:stratum 2} test-a-config-that-requires-governed-refuses-every-host-cli
  (with-redefs [config/user-config-requires-governed? (constantly true)]
    (doseq [backend every-cli-backend
            kind [:complete :stream]]
      (testing (str "given that config, a " (name backend) " client, " (name kind) " → refused, naming the config")
        (let [{:keys [response starts]} (run-recorded (llm/create-client {:backend backend}) kind)]
          (is (empty? starts))
          (is (refused? response))
          (is (= (msg/t :client.system/host-cli-config-refused {:backend (name backend)})
                 (get-in response [:error :message]))))))
    (doseq [kind [:complete :stream]]
      (testing (str "given that config, a mock client, " (name kind) " → not refused, and no host process starts")
        (let [{:keys [response starts]} (run-recorded (llm/mock-client {:output "ok"}) kind
                                                      {:prompt "p" :empty-stream-fallback? false})]
          (is (empty? starts))
          (is (= "ok" (:content response))))))
    (testing "given that config, an HTTP backend client → not refused"
      (is (nil? (governed/host-exec-refusal (llm/create-client {:backend :anthropic-api}) false))))
    (testing "given that config, a governed client → refused with the governed run's message"
      (is (= (msg/t :client.system/host-exec-refused {:backend "claude"})
             (get-in (run-recorded (llm/governed-client (llm/create-client {:backend :claude})) :complete)
                     [:response :error :message]))))
    (testing "given that config, a client whose exec function runs in the capsule → the capsule runs it"
      (let [executed (atom [])
            execute! (fn [_executor _env-id cmd _opts]
                       (swap! executed conj cmd)
                       {:ok? true :data {:stdout (completion/mock-claude-output "ok" 0) :stderr "" :exit-code 0}})
            client (llm/create-client {:backend :claude
                                       :exec-fn (capsule-exec/capsule-exec-fn {:execute! execute! :copy-to! (fn [& _] {:ok? true})
                                                                               :executor ::executor :env-id "env-1"
                                                                               :workdir "/workspace"})})
            {:keys [response starts]} (run-recorded client :complete)]
        (is (= ["ok" "claude" []] [(:content response) (some #{"claude"} (first @executed)) starts]))))))

(deftest ^{:stratum 2} test-a-capsule-exec-function-runs-a-governed-call
  (testing "given a governed client whose exec function runs in the capsule → the capsule runs the call"
    (let [executed (atom [])
          {:keys [response starts]} (run-recorded (capsule-client executed :claude) :complete)]
      (is (true? (:success response)))
      (is (= "ok" (:content response)))
      (is (some #{"claude"} (first @executed)))
      (is (empty? starts))))
  (testing "given such an echo client streaming → the capsule runs it: echo does not stream"
    (let [executed (atom [])
          {:keys [response starts]} (run-recorded (capsule-client executed :echo) :stream)]
      (is (not (refused? response)))
      (is (some #{"echo"} (first @executed)))
      (is (empty? starts)))))

(deftest ^{:stratum 2} test-a-capsule-client-runs-both-paths-in-the-capsule
  (let [calls   (atom [])
        capsule {:executor ::executor :env-id "env-1" :workdir "/workspace"
                 :execute!  (fn [_executor _env-id cmd _opts]
                              (swap! calls conj [:execute! cmd])
                              {:ok? true :data {:stdout (completion/mock-claude-output "ok" 0) :stderr "" :exit-code 0}})
                 :exec-argv (fn [_executor _env-id cmd _opts]
                              (swap! calls conj [:exec-argv cmd])
                              {:ok? true :data {:argv ["podman" "exec" "c1"]}})
                 :copy-to!  (fn [& _] {:ok? true :data {}})}
        client  (llm/capsule-client (llm/create-client {:backend :claude}) capsule)]
    (testing "given a host claude client made a capsule client → governed"
      (is (llm/client-governed? client)))
    (testing "and its buffered call → runs through execute!, nothing starts on the host"
      (let [{:keys [response starts]} (run-recorded client :complete)]
        (is (= "ok" (:content response)))
        (is (= [:execute!] (map first @calls)))
        (is (some #{"claude"} (second (first @calls))))
        (is (empty? starts))))
    (testing "and its streaming call → only the exec argv starts on the host; the CLI is in the capsule command"
      (reset! calls [])
      (let [{:keys [starts]} (run-recorded client :stream {:prompt "p" :empty-stream-fallback? false})]
        (is (= [["podman" "exec" "c1"]] starts))
        (is (= [:exec-argv] (map first @calls)))
        (is (some #{"claude"} (second (first @calls))))))
    (testing "and a role's client derived from it → keeps both"
      (is (= (select-keys client [:exec-fn :stream-exec-fn])
             (select-keys (llm/client-with-model client "claude-sonnet-4-6") [:exec-fn :stream-exec-fn]))))
    (testing "given nil or a value that is not a map → returned unchanged"
      (is (nil? (llm/capsule-client nil capsule)))
      (is (= ::custom (llm/capsule-client ::custom capsule))))))

(deftest ^{:stratum 2} test-a-refused-call-adds-nothing-to-the-usage-ledger
  (testing "given a governed client with a ledger → a refused call is not counted"
    (let [ledger (llm/create-usage-ledger)
          client (llm/governed-client (llm/create-client {:backend :claude :usage-ledger ledger}))]
      (run-recorded client :complete)
      (run-recorded client :stream)
      (is (zero? (:calls (llm/usage-totals ledger)))))))

(deftest ^{:stratum 2} test-one-host-exec-function-refuses-a-stream
  (doseq [[exec-key request why]
          [[:exec-fn {:prompt "p"} "its stream exec function is the host one"]
           [:stream-exec-fn {:prompt "p"} "an empty stream retries through the host capture one"]
           [:stream-exec-fn {:prompt "p" :system "s" :empty-stream-fallback? false}
            "with the retry off, the capture one's mark still places the system prompt"]]]
    (testing (str "given a governed claude stream with only " (name exec-key) " in the capsule → refused: " why)
      (let [executed (atom [])
            {:keys [response starts]} (run-recorded (capsule-client executed :claude exec-key) :stream request)]
        (is (refused? response))
        (is (empty? @executed))
        (is (empty? starts)))))
  (testing "given a host capture exec function → a Claude call's system prompt goes to a host file"
    (is (string? (llm-client/call-with-system-prompt (capsule-client (atom []) :claude :stream-exec-fn)
                                                     {:system "s"} :system-prompt-file)))))

(deftest ^{:stratum 2} test-a-refused-call-delivers-no-system-prompt
  (testing "given a governed client and a request with a system prompt → refused before the system prompt is delivered"
    (let [deliveries (atom 0)
          client (llm/governed-client (llm/create-client {:backend :claude}))]
      (with-redefs [system-prompt/call-with-system-prompt (fn [_backend-config request f]
                                                            (swap! deliveries inc)
                                                            (f request))]
        (doseq [kind [:complete :stream]]
          (is (refused? (:response (run-recorded client kind {:prompt "p" :system "s"}))))))
      (is (zero? @deliveries)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.llm.governed-client-test)
  :leave-this-here)
