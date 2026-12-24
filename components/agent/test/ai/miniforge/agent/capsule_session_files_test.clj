;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.agent.capsule-session-files-test
  "A governed session's config goes in the capsule's session files, which
   the agent cannot change, and its writable directory is outside the
   checkout. Without its session files the agent CLI does not start."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.agent.capsule-session-support :as support]
   [ai.miniforge.agent.messages :as messages]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} recording-exec [log]
  (fn [_executor _env-id command _opts]
    (swap! log conj command)
    {:ok? true :data {:exit-code 0 :stdout "" :stderr ""}}))

(defn- ^{:stratum 0} host-exec
  "An exec! that runs each command with sh in its :workdir on this host:
   the capsule stand-in for the git test."
  [_executor _env-id command {:keys [workdir]}]
  (let [{:keys [exit out err]} (shell/sh "sh" "-c" command :dir workdir)]
    {:ok? true :data {:exit-code exit :stdout out :stderr err}}))

(defn- ^{:stratum 0} temp-dir [prefix]
  (str (Files/createTempDirectory prefix (make-array FileAttribute 0))))

(defn- ^{:stratum 0} delete-tree! [path]
  (doseq [^java.io.File f (reverse (file-seq (io/file path)))]
    (.delete f)))

(defn- ^{:stratum 0} git! [dir & args]
  (apply shell/sh "git" "-c" "user.name=t" "-c" "user.email=t@example.com" "-c" "core.excludesFile=/dev/null"
         (concat args [:dir dir])))

(deftest ^{:stratum 0} test-cleanup-removes-the-session-files-after-a-failed-step
  (testing "given a directory removal that throws and a file removal interrupted → both ran, and the interrupt stays set"
    (let [calls (atom [])
          session {:exec! (fn [& _] (swap! calls conj :rm) (throw (ex-info "no container" {})))
                   :remove-session-files! (fn [_ _ id] (swap! calls conj id) (throw (InterruptedException.)))
                   :executor :capsule :environment-id "env-1" :session-id "s-1" :dir "/tmp/x" :workdir "/workspace"}
          _ (is (not (.isInterrupted (Thread/currentThread))) "no interrupt before the cleanup")
          interrupted? (do (session/cleanup-capsule-session! session) (Thread/interrupted))]
      (is (= [:rm "s-1"] @calls))
      (is (true? interrupted?))))
  (testing "given a directory removal that answers an interrupt as data → the file removal runs with the flag clear, and it is set after"
    (let [seen (atom nil)
          _ (session/cleanup-capsule-session! {:exec! (fn [& _] (.interrupt (Thread/currentThread)) {:ok? false :error {:code :interrupted}})
                                               :remove-session-files! (fn [& _] (reset! seen (.isInterrupted (Thread/currentThread))))
                                               :dir "/tmp/x"})
          interrupted? (Thread/interrupted)]
      (is (= [false true] [@seen interrupted?]))))
  (testing "given a directory removal that throws a JVM Error → it propagates, and the file removal does not run"
    (let [removed (atom false)]
      (is (thrown? LinkageError (session/cleanup-capsule-session! {:exec! (fn [& _] (throw (LinkageError. "fixture")))
                                                                   :remove-session-files! (fn [& _] (reset! removed true))
                                                                   :dir "/tmp/x"})))
      (is (false? @removed))))
  (testing "given both steps working and no interrupt → none set afterwards"
    (session/cleanup-capsule-session! {:exec! (constantly {:ok? true}) :remove-session-files! (constantly {:ok? true}) :dir "/tmp/x"})
    (is (false? (Thread/interrupted)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} governed-context [log extra]
  (merge {:execution/mode           :governed
          :execution/executor       :capsule
          :execution/environment-id "env-1"
          :execution/capsule-workdir "/workspace"
          :execution/execute-fn     (recording-exec log)
          :agent/role               :implementer}
         extra))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-config-is-written-as-session-files
  (let [calls (atom [])
        log   (atom [])
        seen  (atom nil)]
    (session/with-session (governed-context log (support/session-files-context calls))
                          (fn [s] (reset! seen s) :done))
    (let [{:keys [dir session-id mcp-config-path supervision]} @seen
          config-dir (str "/run/miniforge-session/" session-id)
          server (get-in (json/parse-string (support/written-file calls "mcp-config.json"))
                         ["mcpServers" "context"])]
      (testing "given a governed session → both files written once, under its session id"
        (is (= [[:write session-id #{"mcp-config.json" "claude-settings.json"}]]
               (keep (fn [[op id files]] (when (= :write op) [op id (set (keys files))])) @calls))))
      (testing "and the CLI is pointed at them in the session-file directory"
        (is (= (str config-dir "/mcp-config.json") mcp-config-path))
        (is (= (str config-dir "/claude-settings.json") (:settings-path supervision))))
      (testing "and the context server writes to the session's /tmp directory"
        (is (str/starts-with? dir "/tmp/miniforge-artifacts-"))
        (is (= {"command" "bb" "args" ["miniforge" "context-server" "--artifact-dir" dir]} server)))
      (testing "and no config is written through the executor's shell"
        (is (not-any? #(re-find #"mcp-config\.json|claude-settings\.json" %) @log)))
      (testing "and both are removed afterwards"
        (is (= [:remove session-id] (last @calls)))
        (is (some #{(str "rm -rf '" dir "'")} @log))))))

(deftest ^{:stratum 2} test-the-cli-does-not-start-without-session-files
  (testing "given no session-file writer in the context → a terminal refusal, no body, nothing read, the session removed"
    (let [log (atom [])
          ran (atom false)
          {:keys [llm-result] :as r} (session/with-session (governed-context log {}) (fn [_] (reset! ran true)))]
      (is (= [false "session-files-refused" (messages/t :artifact-session/session-files-fn-missing)]
             [(:success llm-result) (get-in llm-result [:error :type]) (get-in llm-result [:error :message])]))
      (is (= [:fault {:missing :execution/write-session-files-fn :component :agent/artifact-session}]
             ((juxt :anomaly/type :anomaly/data) (:anomaly llm-result))))
      (is (session/allowlist-refused? llm-result))
      (is (= [nil {} :capsule] ((juxt :artifact :worktree-artifacts :session-mode) r)))
      (is (false? @ran))
      (is (= 1 (count (filter #(str/starts-with? % "rm -rf '/tmp/miniforge-artifacts-") @log))) "removed once")
      (is (not-any? #(str/starts-with? % "cat ") @log) "nothing read")))
  (doseq [[written reason] (concat [[{:ok? false :error {:code :pod-not-found :message "no pod"}} "no pod"]
                                    [{:ok? false :error {:code :pod-not-found :message "no pod"} :data {:dir "/x"}} "no pod"]
                                    [{:ok? false :error {:message nil}} (pr-str {:ok? false :error {:message nil}})]
                                    [{:ok? true :data {}} (pr-str {:ok? true :data {}})]]
                                   (for [d ["/workspace/.cfg" "/workspace" "cfg" "/./workspace//x"]]
                                     [{:ok? true :data {:dir d}} (messages/t :artifact-session/session-files-in-checkout {:dir d})]))]
    (testing (str "given a writer that answers " (pr-str written) " → refused with its reason, the session removed")
      (let [log   (atom [])
            calls (atom [])
            ran   (atom false)
            fns   (assoc (support/session-files-context calls) :execution/write-session-files-fn (constantly written))
            r     (session/with-readonly-session (governed-context log fns) (fn [_] (reset! ran true)))
            [[op session-id]] @calls]
        (is (= [false (messages/t :artifact-session/session-files-failed {:reason reason})]
               [(get-in r [:llm-result :success]) (get-in r [:llm-result :error :message])]))
        (is (= {:component :agent/artifact-session :error (:error written)} (get-in r [:llm-result :anomaly :anomaly/data])))
        (is (= #{:llm-result :codex-answers :codex-answer-log} (set (keys r))))
        (is (false? @ran))
        (is (= [:remove 1] [op (count @calls)]) "only the removal ran")
        (is (some #{(str "rm -rf '/tmp/miniforge-artifacts-" session-id "'")} @log) "of this session"))))
  (testing "given a writer that answers with a sibling of the checkout (/workspace2/cfg) → the body runs"
    (let [fns (assoc (support/session-files-context (atom [])) :execution/write-session-files-fn (constantly {:ok? true :data {:dir "/workspace2/cfg"}}))]
      (is (= :ran (:llm-result (session/with-readonly-session (governed-context (atom []) fns) (fn [_] :ran)))))))
  (testing "given a writer that throws → its exception, the session removed"
    (let [log   (atom [])
          calls (atom [])
          fns   (assoc (support/session-files-context calls)
                       :execution/write-session-files-fn (fn [& _] (throw (ex-info "kubectl gone" {}))))
          e     (try (session/with-session (governed-context log fns) (fn [_] :ran))
                     nil
                     (catch clojure.lang.ExceptionInfo e e))]
      (is (= "kubectl gone" (ex-message e)))
      (is (= :remove (ffirst @calls)))
      (is (some #(str/starts-with? % "rm -rf '/tmp/miniforge-artifacts-") @log)))))

(deftest ^{:stratum 2} test-git-add-all-stages-no-session-directory
  (let [repo   (temp-dir "capsule-checkout")
        mount  (temp-dir "capsule-session-mount")
        calls  (atom [])
        fns    {:execution/write-session-files-fn
                (fn [_executor _env-id session-id files]
                  (swap! calls conj session-id)
                  (doseq [[file-name content] files]
                    (io/make-parents (io/file mount session-id file-name))
                    (spit (io/file mount session-id file-name) content))
                  {:ok? true :data {:dir (str mount "/" session-id)}})
                :execution/remove-session-files-fn (fn [& _] {:ok? true :data {:removed? true}})}
        staged (atom nil)]
    (try
      (git! repo "init" "-q")
      (spit (io/file repo "README.md") "x")
      (git! repo "add" "README.md")
      (git! repo "commit" "-q" "-m" "init")
      (session/with-session
       (merge (governed-context (atom []) fns)
              {:execution/execute-fn host-exec :execution/capsule-workdir repo})
       (fn [s]
         ;; What the agent and the context server write during the session.
         (session/write-context-cache-for-session! s {"src/a.clj" "(ns a)"})
         (host-exec nil nil (str "echo '{}' > '" (:dir s) "/artifact.edn'") {:workdir repo})
         (git! repo "add" "-A")
         (reset! staged (git! repo "status" "--porcelain"))))
      (testing "given a session's files and outputs written during it → git add -A in the checkout stages none"
        (is (= 1 (count @calls)) "the session files were written")
        (is (= [0 ""] ((juxt :exit :out) @staged))))
      (finally
        (delete-tree! repo)
        (delete-tree! mount)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.agent.capsule-session-files-test)
  :leave-this-here)
