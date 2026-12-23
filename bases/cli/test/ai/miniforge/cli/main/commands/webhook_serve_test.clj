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
(ns ai.miniforge.cli.main.commands.webhook-serve-test
  "`mf webhook serve` validates its trigger file and secret, and wires the
   intake and the trigger to one event stream."
  (:require
   [ai.miniforge.artifact.interface :as artifact]
   [ai.miniforge.cli.config :as config]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.main.commands.webhook-serve :as sut]
   [ai.miniforge.cli.main.commands.webhook-triggers :as triggers]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.cli.workflow-runner.execution :as execution]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.webhook-intake.interface :as intake]
   [ai.miniforge.workflow.interface :as workflow]
   [ai.miniforge.workflow.loader :as loader]
   [ai.miniforge.workflow.runner :as runner]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [org.httpkit.client :as http-client]
   [org.httpkit.server :as http-server]
   [slingshot.slingshot :refer [throw+ try+]])
  (:import [java.util.concurrent CountDownLatch TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} rule
  "A trigger rule in the form create-event-trigger reads."
  {:on :pr/merged :repo "miniforge-ai/miniforge" :run {:workflow-id :release-notes}})

(def ^{:stratum 0} merged-delivery
  "A minimal merged pull_request delivery body from this repository."
  (str "{\"action\":\"closed\",\"number\":7,\"repository\":{\"full_name\":\"miniforge-ai/miniforge\"},"
       "\"pull_request\":{\"number\":7,\"merged\":true,\"merge_commit_sha\":\"abc\","
       "\"head\":{\"ref\":\"feat/x\",\"sha\":\"def\",\"repo\":{\"full_name\":\"miniforge-ai/miniforge\"}},"
       "\"base\":{\"ref\":\"main\",\"repo\":{\"full_name\":\"miniforge-ai/miniforge\"}}}}"))

(def ^{:stratum 0} bad-config-files
  "Text that fails its schema, or is not EDN, for each config file the
   server reads at startup, by classpath resource."
  [["config/webhook-intake/listener.edn" "{:webhook-intake/max-body-bytes 0}"]
   ["config/webhook-intake/listener.edn" "{:webhook-intake/max-body-bytes"]
   ["config/workflow/trigger/defaults.edn" "{:trigger/defaults {:run-stop-timeout-ms 0}}"]
   ["config/workflow/trigger/defaults.edn" "{:trigger/defaults"]])

(def ^{:stratum 0} wait-ms
  "Upper bound for a step a test waits on, so one that never happens
   fails the test instead of hanging it."
  5000)

(defn ^{:stratum 0} temp-file
  "A temp file holding `content`."
  [content]
  (let [f (fs/create-temp-file {:suffix ".edn"})]
    (spit (str f) content)
    (str f)))

(defn ^{:stratum 0} run-cmd
  "Run the command with exits turned into return values and output
   captured. Returns {:exit code-or-nil :errors [...] :infos [...]}."
  [opts]
  (let [errors (atom []) infos (atom []) real-stream es/create-event-stream]
    (with-redefs [shared/exit! (fn [code] (throw+ {:exit/test true :code code}))
                  display/print-error #(swap! errors conj %)
                  display/print-info #(swap! infos conj %)
                  messages/t (fn ([k] (name k)) ([k _] (name k)))
                  execution/create-artifact-store (constantly nil)
                  es/create-event-stream (fn [opts] (real-stream (assoc opts :sinks [])))]
      {:exit (try+ (sut/webhook-serve-cmd opts) nil
                   (catch [:exit/test true] {:keys [code]} code))
       :errors @errors
       :infos @infos})))

(deftest ^{:stratum 0} run-options-test
  (let [workflow {:workflow/id :release-notes}
        opened (atom [])
        real-stream es/create-event-stream]
    (with-redefs [context/create-llm-client (fn [wf _spec _quiet] [:client-for (:workflow/id wf)])
                  execution/create-artifact-store (fn [_quiet] (peek (swap! opened conj (Object.))))
                  es/create-event-stream (fn [opts] (real-stream (assoc opts :sinks [])))]
      (testing "a run gets its workflow's LLM client, the operator config names, and a stream and store of its own"
        (with-redefs [config/load-config (constantly {:tenancy {:operator-name "ops"
                                                                :require-operator? true}})]
          (let [opts (sut/run-options workflow {:max-phases 3})
                next-run (sut/run-options workflow {:max-phases 3})]
            (is (= [:client-for :release-notes] (:llm-backend opts)))
            (is (contains? (:acting opts) :acting/principal-id))
            (is (true? (:require-operator? opts)))
            (is (= 3 (:max-phases opts)) "the trigger's options reach the run")
            (is (es/legacy-event-stream? (:event-stream opts)))
            (is (not (identical? (:event-stream opts) (:event-stream next-run))))
            (is (= @opened [(:artifact-store opts) (:artifact-store next-run)]))
            (is (not (identical? (:artifact-store opts) (:artifact-store next-run)))))))
      (testing "config requires an operator and names none: the run is refused before a store opens"
        (reset! opened [])
        (with-redefs [config/load-config (constantly {:tenancy {:require-operator? true}})]
          (is (= :refused (try+ (sut/run-options workflow {})
                                (catch [:anomaly/type :invalid-input] _ :refused)))))
        (is (empty? @opened))))))

(deftest ^{:stratum 0} release-run-test
  (testing "the run's store is closed on a thread a cancelled run's interrupt does not reach, which is set again after"
    (let [closed (atom nil)]
      (with-redefs [execution/close-artifact-store
                    (fn [store] (reset! closed [store (.isInterrupted (Thread/currentThread))]))]
        (.interrupt (Thread/currentThread))
        (sut/release-run! {:artifact-store :run-store}))
      (is (Thread/interrupted) "the interrupt is set again")
      (is (= [:run-store false] @closed)))))

(deftest ^{:stratum 0} stop-all-reports-unfinished-runs-test
  (let [printed (atom [])
        trigger-leaving (fn [unfinished] {:stop-fn (constantly unfinished)})]
    (with-redefs [display/print-error #(swap! printed conj %)]
      (testing "every run ended within the wait: nothing is printed"
        (sut/stop-all! {:stop-fn (fn [] nil)} (trigger-leaving []))
        (is (empty? @printed)))
      (testing "runs still running when the wait ended are printed by workflow"
        (sut/stop-all! {:stop-fn (fn [] nil)} (trigger-leaving [{:workflow-id :deploy}]))
        (is (= 1 (count @printed)))
        (is (str/includes? (first @printed) ":deploy"))))))

(deftest ^{:stratum 0} report-run-failure-test
  (testing "a failed triggered run is printed with its workflow and reason"
    (let [printed (atom nil)]
      (with-redefs [display/print-error #(reset! printed %)]
        (sut/report-run-failure {:workflow-id :deploy} (ex-info "no operator resolves" {})))
      (is (str/includes? @printed ":deploy"))
      (is (str/includes? @printed "no operator resolves")))))

(deftest ^{:stratum 0} listening-url-test
  (let [port sut/default-port
        url-for (fn [url-host] (str "http://" url-host ":" port intake/github-path))]
    (testing "an IPv4 address or a hostname goes in as given"
      (is (= (url-for "127.0.0.1") (sut/listening-url "127.0.0.1" port)))
      (is (= (url-for "hooks.example.com") (sut/listening-url "hooks.example.com" port))))
    (testing "an IPv6 literal goes in brackets, so the URL parses with its port"
      (doseq [[host url-host] [["::1" "[::1]"] ["::" "[::]"]]]
        (let [url (sut/listening-url host port)]
          (is (= (url-for url-host) url))
          (is (= port (.getPort (java.net.URI. url))))
          (is (= url-host (.getHost (java.net.URI. url)))))))
    (testing "an IPv6 zone ID's % is written %25 (RFC 6874)"
      (is (= (url-for "[fe80::1%25en0]") (sut/listening-url "fe80::1%en0" port))))
    (testing "a host already in brackets is not bracketed again"
      (is (= (url-for "[::1]") (sut/listening-url "[::1]" port))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} release-run-outlasts-a-late-cancel-test
  (testing "a cancel landing while the store drains its queued writes neither cuts the drain short nor ends the release first"
    (let [gate (CountDownLatch. 1) writer (agent nil) drained (promise)
          closing (promise) cut-short (promise) released (promise)]
      ;; A queued write still running, and a close that waits for the
      ;; store's writer the way the transit store's close-store does.
      (send-off writer (fn [state] (.await gate) (deliver drained true) state))
      (with-redefs [artifact/close-store (fn [_]
                                           (deliver closing true)
                                           (try (await-for wait-ms writer)
                                                (catch InterruptedException e (deliver cut-short true) (throw e))))]
        (let [run (future (sut/release-run! {:artifact-store :run-store})
                          (deliver released [(realized? drained) (Thread/interrupted)]))]
          (is (deref closing wait-ms false) "premise: the close began")
          (future-cancel run)
          (.countDown gate)
          (is (= [true true] (deref released wait-ms nil))
              "the release returned after the drain, with the cancel's interrupt set again")
          (is (not (realized? cut-short)) "the cancel did not cut the drain short"))))))

(deftest ^{:stratum 1} trigger-config-test
  (testing "a rule needs an intake event type, a :repo, a keyword :workflow-id, and well-formed optional fields"
    (is (= {:triggers [rule]} (triggers/trigger-config (pr-str {:triggers [rule]}))))
    (is (some? (triggers/trigger-config (pr-str {:triggers [(assoc rule :branch-pattern "feat/.*")]}))))
    (is (some? (triggers/trigger-config
                (pr-str {:triggers [(-> rule
                                        (assoc :match {:pr/base-branch "main"})
                                        (assoc-in [:run :input-from-event] {:branch :pr/branch}))]}))))
    (doseq [bad [(dissoc rule :on) (assoc rule :on :pr/ci-passed) (dissoc rule :repo)
                 (assoc rule :branch-pattern "feat/(") (update rule :run dissoc :workflow-id)
                 (assoc-in rule [:run :workflow-id] 42) (assoc-in rule [:run :workflow-id] "release-notes")
                 (assoc rule :match true) (assoc-in rule [:run :input-from-event] true)
                 (assoc rule :run :release-notes)]]
      (is (nil? (triggers/trigger-config (pr-str {:triggers [bad]}))) (pr-str bad)))
    (is (nil? (triggers/trigger-config (pr-str {:triggers []}))))
    (is (nil? (triggers/trigger-config "{:triggers")))))

(deftest ^{:stratum 1} refusals-exit-1-test
  (testing "no trigger file"
    (is (= {:exit 1 :errors ["triggers-required"]} (select-keys (run-cmd {}) [:exit :errors]))))
  (testing "a file that is not a trigger file, or no file there"
    (is (= ["triggers-invalid"] (:errors (run-cmd {:triggers (temp-file "[]")}))))
    (is (= ["triggers-invalid"] (:errors (run-cmd {:triggers "/no/such/rules.edn"})))))
  (testing "no webhook secret file"
    (is (= {:exit 1 :errors ["secret-required"]}
           (select-keys (run-cmd {:triggers (temp-file (pr-str {:triggers [rule]})) :port 0})
                        [:exit :errors])))))

(deftest ^{:stratum 1} bad-config-refuses-the-start-test
  (testing "a config file that is not EDN or fails its schema refuses the start before the intake binds a port"
    (let [real-resource io/resource]
      (doseq [[resource text] bad-config-files]
        (let [bound (atom false)
              url (io/as-url (io/file (temp-file text)))]
          (with-redefs [io/resource (fn ([n] (if (= resource n) url (real-resource n)))
                                      ([n loader] (real-resource n loader)))
                        http-server/run-server (fn [& _] (reset! bound true))]
            (is (= {:exit 1 :errors ["start-refused"]}
                   (select-keys (run-cmd {:triggers (temp-file (pr-str {:triggers [rule]}))
                                          :secret-file (temp-file "s3cret")
                                          :port 0})
                                [:exit :errors]))
                (str resource " " text)))
          (is (false? @bound) (str resource " " text)))))))

(deftest ^{:stratum 1} unreadable-files-exit-1-test
  (let [unreadable (fn [content]
                     (let [path (temp-file content)]
                       (.setReadable (fs/file path) false false)
                       path))
        ;; Root reads a file whatever its mode. There the trigger case
        ;; would test nothing, and the secret case would start the real
        ;; listener and block forever, so neither runs and the premise
        ;; fails instead.
        premise? (not (.canRead (fs/file (unreadable "x"))))]
    (is premise? "premise: this user cannot read a mode-000 file")
    (when premise?
      (testing "a trigger file the user cannot read"
        (is (= {:exit 1 :errors ["triggers-invalid"]}
               (select-keys (run-cmd {:triggers (unreadable (pr-str {:triggers [rule]}))}) [:exit :errors]))))
      (testing "a webhook secret file the user cannot read"
        (is (= {:exit 1 :errors ["secret-required"]}
               (select-keys (run-cmd {:triggers (temp-file (pr-str {:triggers [rule]}))
                                      :secret-file (unreadable "s3cret")
                                      :port 0})
                            [:exit :errors])))))))

(deftest ^{:stratum 1} intake-and-trigger-share-a-stream-test
  (testing "a signed delivery reaches the stream the trigger listens on"
    (let [started (atom nil) hook (atom nil) seen (atom nil) published (atom [])
          real-start intake/start!]
      (with-redefs [sut/block-forever! (fn [] nil)
                    sut/add-shutdown-hook! #(reset! hook %)
                    intake/start! (fn [opts] (reset! started (real-start opts)))
                    workflow/create-event-trigger (fn [stream config opts]
                                                    (es/subscribe! stream :test #(swap! published conj %))
                                                    (reset! seen {:config config :opts opts :stream stream})
                                                    {:stop-fn (fn [] nil)})]
        (is (nil? (:exit (run-cmd {:triggers (temp-file (pr-str {:triggers [rule]}))
                                   :secret-file (temp-file "s3cret\n")
                                   :port 0})))))
      (try
        (is (= [rule] (get-in @seen [:config :triggers])))
        (is (not (contains? (:opts @seen) :event-stream)) "runs publish on streams of their own")
        (is (= sut/run-options (get-in @seen [:opts :prepare-run-opts])) "each run gets run-options")
        (is (= sut/release-run! (get-in @seen [:opts :release-run-opts])) "each run's store closes with it")
        (is (not (contains? (:opts @seen) :artifact-store)) "no artifact store outlives a run")
        (is (= "127.0.0.1" (:host @started)) "binds loopback when --host is absent")
        (let [response @(http-client/post (str "http://127.0.0.1:" (:port @started) intake/github-path)
                                          {:headers {"X-GitHub-Event" "pull_request"
                                                     "X-GitHub-Delivery" "d-1"
                                                     "X-Hub-Signature-256"
                                                     (intake/sign "s3cret" (.getBytes merged-delivery "UTF-8"))}
                                           :body merged-delivery})]
          (is (= 202 (:status response)))
          (is (= [:pr/merged] (mapv :event/type @published))))
        (finally (@hook))))))

(deftest ^{:stratum 1} triggered-runs-leave-no-counters-on-the-server-stream-test
  (testing "runs the trigger starts number their events on streams of their own, so the server's stream does not grow"
    (let [real-stream es/create-event-stream server (atom nil) errors (atom [])
          run-streams (atom []) released (CountDownLatch. 3)]
      (with-redefs [es/create-event-stream (fn [opts] (real-stream (assoc opts :sinks [])))
                    intake/start! (fn [{:keys [stream]}] (reset! server stream) {:stop-fn (fn [] nil)})
                    config/load-config (constantly {})
                    context/create-llm-client (constantly nil)
                    execution/create-artifact-store (constantly nil)
                    execution/close-artifact-store (fn [_] (.countDown released))
                    display/print-error #(swap! errors conj %)
                    loader/load-workflow (fn [& _] {:workflow {:workflow/id :release-notes}})
                    ;; A run numbers its events, and a DAG child's, on the
                    ;; stream it was given, as run-pipeline does.
                    runner/run-pipeline (fn [_ _ {stream :event-stream}]
                                          (swap! run-streams conj stream)
                                          (es/publish! stream (es/workflow-started stream (random-uuid)))
                                          (es/publish! stream (es/workflow-started stream (random-uuid)))
                                          {:execution/status :completed})]
        (let [{:keys [stop-fn]} (sut/start! {:triggers [rule]} "s3cret" {})
              before (select-keys @@server [:sequence-numbers :quiesced-workflows :subscribers])]
          (try
            (dotimes [_ 3]
              (es/publish! @server {:event/type :pr/merged :event/id (random-uuid)
                                    :event/timestamp (java.util.Date.) :pr/repo (:repo rule)}))
            (is (.await released wait-ms TimeUnit/MILLISECONDS) "premise: three runs ran and ended")
            (is (empty? @errors))
            (is (= before (select-keys @@server [:sequence-numbers :quiesced-workflows :subscribers])))
            (is (= 3 (count (distinct (map System/identityHashCode @run-streams)))) "one stream per run")
            (is (every? #(= 2 (count (:sequence-numbers @%))) @run-streams))
            (finally (stop-fn))))))))
