;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.llm.capsule-exec-test
  "The capsule exec functions, with a recording stand-in executor. The
   streaming cases start `sh` on the host: one prints a line, reads one from
   its stdin and prints it; the others run `true`."
  (:require
   [ai.miniforge.llm.messages :as msg]
   [ai.miniforge.llm.network-monitor :as nnm]
   [ai.miniforge.llm.progress-monitor :as pm]
   [ai.miniforge.llm.protocols.impl.llm-client :as llm-client]
   [ai.miniforge.llm.protocols.impl.llm-client.agent-processes :as agent-processes]
   [ai.miniforge.llm.protocols.impl.llm-client.capsule-exec :as sut]
   [ai.miniforge.llm.protocols.impl.llm-client.completion :as completion]
   [ai.miniforge.llm.protocols.impl.llm-client.settings :as settings]
   [ai.miniforge.llm.protocols.impl.llm-client.stream-exec :as stream-exec]
   [ai.miniforge.llm.protocols.impl.llm-client.subprocess :as subprocess]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} capsule
  "A capsule map whose executor functions record into `calls` (copy-to!
   records the host file's text) and answer with the given results."
  [calls & {:keys [execute-result argv-result copy-result]
            :or {execute-result {:ok? true :data {:stdout "out" :stderr "err" :exit-code 3}}
                 argv-result    {:ok? true :data {:argv ["sh" "-c" "printf 'a\\n'; read x; printf '%s\\n' \"$x\""]}}
                 copy-result    {:ok? true :data {}}}}]
  {:executor ::executor :env-id "env-1" :workdir "/workspace"
   :execute! (fn [executor env-id cmd opts]
               (swap! calls conj [:execute! executor env-id cmd opts])
               execute-result)
   :exec-argv (fn [executor env-id cmd opts]
                (swap! calls conj [:exec-argv executor env-id cmd opts])
                argv-result)
   :copy-to! (fn [executor env-id local remote]
               (swap! calls conj [:copy-to! executor env-id local remote (slurp local)])
               copy-result)})

(def ^{:stratum 0} agent-env
  "A stand-in agent environment, unlike this process's."
  {"MINIFORGE_TEST_AGENT_ENV" "1"})

(defn- ^{:stratum 0} calls-of [calls kind]
  (filter #(= kind (first %)) @calls))

(deftest ^{:stratum 0} test-the-workdir-wrapper-reads-the-prompt-file
  (testing "given the wrapper run by sh → the command runs in the workdir with the file as stdin, and the file is gone"
    (let [dir (.toFile (java.nio.file.Files/createTempDirectory "capsule-exec-test" (make-array java.nio.file.attribute.FileAttribute 0)))
          prompt (io/file dir "prompt.txt")]
      (spit prompt "the prompt")
      (let [{:keys [exit out]} (apply shell/sh (sut/capsule-command (str dir) (str prompt)
                                                                    ["sh" "-c" "pwd -P; cat"]))]
        (is (zero? exit))
        (is (= [(.getCanonicalPath dir) "the prompt"] (str/split-lines out)))
        (is (not (.exists prompt))))
      (testing "and given a workdir that does not exist → the command does not run, with or without a prompt file"
        (doseq [prompt-path [nil (str prompt)]]
          (spit prompt "p")
          (let [{:keys [exit out]} (apply shell/sh (sut/capsule-command (str dir "/missing") prompt-path
                                                                        ["sh" "-c" "echo ran"]))]
            (is (= 1 exit) (pr-str prompt-path))
            (is (not (str/includes? out "ran")) (pr-str prompt-path))
            (when prompt-path
              (is (not (.exists prompt)) "the prompt is removed though the command did not run"))))
        (.delete prompt))
      (.delete dir))))

(deftest ^{:stratum 0} test-each-call-gets-a-new-empty-home
  ;; A stand-in mktemp first on PATH records its arguments and makes each
  ;; HOME under `homes`, so every directory a call makes can be checked gone.
  (let [dir    (.toFile (java.nio.file.Files/createTempDirectory "capsule-home-test" (make-array java.nio.file.attribute.FileAttribute 0)))
        homes  (doto (io/file dir "homes") .mkdir)
        bin    (doto (io/file dir "bin") .mkdir)
        args   (io/file dir "mktemp-args")
        prompt (io/file dir "prompt.txt")
        path   (System/getenv "PATH")
        env    {"PATH" (str bin ":" path) "REAL_PATH" path "HOMES" (str homes) "ARGS" (str args)}
        run    (fn [workdir prompt-path]
                 (when prompt-path (spit prompt "p"))
                 (apply shell/sh (concat (sut/capsule-command workdir prompt-path
                                                              ["sh" "-c" "printf '%s\\n' \"$HOME\"; ls -A \"$HOME\" | wc -l; touch \"$HOME/.codex\"; exit 7"])
                                         [:env env])))]
    (spit (io/file bin "mktemp") "#!/bin/sh\nprintf '%s\\n' \"$*\" >> \"$ARGS\"\nPATH=$REAL_PATH exec mktemp -d \"$HOMES/home.XXXXXX\"\n")
    (.setExecutable (io/file bin "mktemp") true)
    (testing "given three calls, with and without a prompt file → each HOME new and empty, the argv's exit kept"
      (let [results (mapv #(run (str dir) %) [nil (str prompt) nil])
            lines   (map (comp str/split-lines :out) results)]
        (is (= [7 7 7] (map :exit results)) (pr-str results))
        (is (= 3 (count (set (map first lines)))))
        (is (every? #(str/starts-with? % (str homes "/home.")) (map first lines)))
        (is (= ["0" "0" "0"] (map (comp str/trim second) lines)) "nothing one call wrote is in the next HOME")))
    (testing "given a workdir that does not exist → the HOME it made is removed too, and the prompt file"
      (doseq [p [nil (str prompt)]]
        (is (= 1 (:exit (run (str dir "/missing") p))))
        (is (not (.exists prompt)))))
    (testing "given mktemp failing → the argv does not run, and the prompt file is removed"
      (let [failing (doto (io/file dir "failing-bin") .mkdir)]
        (spit (io/file failing "mktemp") "#!/bin/sh\nexit 1\n")
        (.setExecutable (io/file failing "mktemp") true)
        (doseq [p [nil (str prompt)]]
          (when p (spit prompt "p"))
          (let [result (apply shell/sh (concat (sut/capsule-command (str dir) p ["sh" "-c" "echo ran"])
                                               [:env (assoc env "PATH" (str failing ":" path))]))]
            (is (= 1 (:exit result)) (pr-str result))
            (is (not (str/includes? (:out result) "ran")))
            (is (not (.exists prompt)))))))
    (testing "given a prompt file → it is gone while the argv runs, which reads it on stdin"
      (spit prompt "the prompt")
      (let [result (apply shell/sh (concat (sut/capsule-command (str dir) (str prompt)
                                                                ["sh" "-c" "cat; test -e \"$0\" && echo present || echo gone" (str prompt)])
                                           [:env env]))]
        (is (= "the promptgone\n" (:out result)) (pr-str result))))
    (testing "given a prompt file that cannot be opened → the argv does not run, and the HOME it made is removed"
      (let [result (apply shell/sh (concat (sut/capsule-command (str dir) (str dir "/missing.txt") ["sh" "-c" "echo ran"])
                                           [:env env]))]
        (is (not= 0 (:exit result)))
        (is (not (str/includes? (:out result) "ran")))))
    (testing "given errexit set (bash -e) and an argv that fails → the argv's status, and its HOME removed"
      (doseq [p [nil (str prompt)]]
        (when p (spit prompt "p"))
        (let [script-and-args (drop 2 (sut/capsule-command (str dir) p ["sh" "-c" "exit 7"]))]
          (is (= 7 (:exit (apply shell/sh (concat ["bash" "-e" "-c"] script-and-args [:env env]))))))))
    (testing "→ every HOME was asked for under /tmp, and none is left"
      (is (= (repeat 9 "-d /tmp/miniforge-home.XXXXXX") (str/split-lines (slurp args))))
      (is (empty? (.list homes))))
    (run! io/delete-file (reverse (file-seq dir)))))

(deftest ^{:stratum 0} test-the-capsule-deadline-is-never-unbounded
  (testing "given no monitor, or a monitor made with a nil, zero or negative :max-total-ms → the default most total time"
    (doseq [monitor [nil (pm/create-progress-monitor {:max-total-ms nil}) (pm/create-progress-monitor {:max-total-ms 0})
                     (pm/create-progress-monitor {:max-total-ms -1})]]
      (is (= (stream-exec/default-max-total-ms) (sut/stream-deadline-ms monitor)))
      (is (pos-int? (sut/stream-deadline-ms monitor)))))
  (testing "given no monitor → the stream's own setting, not another default of the same value"
    (with-redefs [stream-exec/default-max-total-ms (constantly 4321)]
      (is (= 4321 (sut/stream-deadline-ms nil)))))
  (testing "given a monitor with a most total time → that time"
    (is (= 1234567 (sut/stream-deadline-ms (pm/create-progress-monitor {:max-total-ms 1234567}))))))

(def ^{:stratum 0} session
  "The capsule session a call carries: its system prompt file."
  {:id "system-1" :files {"system-prompt.txt" "the system"}})

(defn- ^{:stratum 0} session-dir
  "A session's directory, as the executor's `capsule-session-dir` gives it."
  [id]
  (str "/run/miniforge-session/" id))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-both-functions-are-marked-as-capsule-exec
  (is (completion/capsule-exec? (sut/capsule-exec-fn (capsule (atom [])))))
  (is (completion/capsule-exec? (sut/capsule-stream-exec-fn (capsule (atom []))))))

(deftest ^{:stratum 1} test-the-buffered-call-runs-in-the-capsule
  (testing "given a prompt on stdin → copied into the capsule, the CLI reads it there in the workdir"
    (let [calls (atom [])
          result ((sut/capsule-exec-fn (capsule calls)) ["codex" "exec" "-"] {:stdin "the prompt"})
          [[_ _ _ local remote text]] (calls-of calls :copy-to!)
          [[_ executor env-id cmd opts]] (calls-of calls :execute!)]
      (is (= {:out "out" :err "err" :exit 3} result))
      (is (= {:timeout-ms (completion/default-exec-timeout-ms)} opts) "bounded as the host call is")
      (is (= "the prompt" text))
      (is (not (.exists (io/file local))) "the host copy is removed")
      (is (str/starts-with? remote "/tmp/miniforge-prompt-"))
      (is (= [::executor "env-1"] [executor env-id]))
      (is (= ["sh" "-c" sut/run-in-workdir-reading "sh" "/workspace" remote "codex" "exec" "-"] cmd))))
  (testing "given no stdin → nothing copied, the CLI runs in the workdir"
    (let [calls (atom [])]
      ((sut/capsule-exec-fn (capsule calls)) ["claude" "-p" "x"])
      (is (empty? (calls-of calls :copy-to!)))
      (is (= ["sh" "-c" sut/run-in-workdir "sh" "/workspace" "claude" "-p" "x"]
             (nth (first (calls-of calls :execute!)) 3)))))
  (testing "given a failed copy → a failed result, and the CLI does not run"
    (let [calls (atom [])
          result ((sut/capsule-exec-fn (capsule calls :copy-result {:ok? false :error {:message "disk full"}}))
                  ["codex" "exec" "-"] {:stdin "p"})]
      (is (= 1 (:exit result)))
      (is (= (msg/t :capsule/prompt-copy-failed {:reason "disk full"}) (:err result)))
      (is (true? (:not-started? result)) "marked as never started")
      (is (not (.exists (io/file (nth (first (calls-of calls :copy-to!)) 3)))) "the host copy is removed")
      (is (empty? (calls-of calls :execute!)))))
  (testing "given a success with no exit code, or one that is not an integer → a failed result naming it"
    (doseq [reply [{:ok? true :data {:stdout "out"}} {:ok? true :data {:stdout "out" :exit-code "0"}}
                   {:ok? true :data {:stdout "out" :exit-code 0.0}}]]
      (let [result ((sut/capsule-exec-fn (capsule (atom []) :execute-result reply)) ["claude" "-p" "x"])]
        (is (= [1 (msg/t :capsule/exec-result-malformed {:result (pr-str reply)})] [(:exit result) (:err result)])
            (pr-str reply))
        (is (nil? (:not-started? result)) "the CLI ran"))))
  (testing "given an executor error → a failed result naming it"
    (let [result ((sut/capsule-exec-fn (capsule (atom []) :execute-result {:ok? false :error {:message "gone"}}))
                  ["claude" "-p" "x"])]
      (is (= [1 (msg/t :capsule/exec-failed {:reason "gone"})] [(:exit result) (:err result)]))
      (is (nil? (:not-started? result)) "the CLI may have run"))))

(defn- ^{:stratum 1} event-capsule
  "A capsule map that records into `events`, in order, each session write
   ([:write id files]) and removal ([:remove id]), each copy ([:copy]) and
   the CLI's start ([:cli]): the buffered CLI is the execute! of the
   wrapper, the streaming one the host stream of the exec argv. `fail`
   names what fails: :write (a failed result), :misplaced (written
   elsewhere), or :cli or :remove (a throw)."
  [events fail]
  {:executor ::executor :env-id "env-1" :workdir "/workspace" :session-dir session-dir
   :execute!  (fn [_ _ _ _]
                (swap! events conj [:cli])
                (when (= :cli fail) (throw (ex-info "executor gone" {})))
                {:ok? true :data {:stdout "out" :exit-code 0}})
   :exec-argv (fn [_ _ _ _] {:ok? true :data {:argv ["true"]}})
   :copy-to!  (fn [_ _ _ _] (swap! events conj [:copy]) {:ok? true :data {}})
   :write-session-files!  (fn [_ _ id files]
                            (swap! events conj [:write id files])
                            (case fail
                              :write     {:ok? false :error {:message "disk full"}}
                              :misplaced {:ok? true :data {:dir "/workspace/.session"}}
                              {:ok? true :data {:dir (session-dir id)}}))
   :remove-session-files! (fn [_ _ id]
                            (swap! events conj [:remove id])
                            (when (= :remove fail) (throw (ex-info "executor gone" {})))
                            {:ok? true :data {:removed? true}})})

(defn- ^{:stratum 1} run-call
  "Make a `kind` (:buffered or :streaming) call carrying `session` on
   `capsule`, the stream's start recorded in `events` (and thrown when `fail`
   is :cli) in place of a host process."
  [kind capsule events fail]
  (with-redefs [stream-exec/stream-exec-fn (fn [_argv _on-line _opts]
                                             (swap! events conj [:cli])
                                             (when (= :cli fail) (throw (ex-info "executor gone" {})))
                                             {:out "out" :err "" :exit 0})]
    (if (= :buffered kind)
      ((sut/capsule-exec-fn capsule) ["claude" "-p"] {:stdin "p" :capsule-session session})
      ((sut/capsule-stream-exec-fn capsule) ["claude" "-p"] identity {:stdin "p" :capsule-session session}))))

(deftest ^{:stratum 1} test-env-entries-are-refused-before-anything-runs
  (doseq [[label run!] [["buffered" #((sut/capsule-exec-fn %) ["opencode" "run"] {:env {"K" "secret"} :stdin "p"})]
                        ["streaming" #((sut/capsule-stream-exec-fn %) ["opencode" "run"] identity
                                       {:env {"K" "secret"} :stdin "p"})]]]
    (testing label
      (let [calls (atom [])
            result (run! (capsule calls))]
        (is (= 1 (:exit result)))
        (is (= (msg/t :capsule/env-refused {:names ["K"]}) (:err result)))
        (is (true? (:not-started? result)))
        (is (not (str/includes? (:err result) "secret")))
        (is (empty? @calls))))))

(deftest ^{:stratum 1} test-the-streaming-call-runs-only-the-exec-argv-on-the-host
  (testing (str "given a stream call with a workdir and a prompt → the host runs the exec argv with this process's"
                " environment, no host working directory, nothing written to its stdin, and the stdin held open")
    (let [calls (atom [])
          starts (atom [])
          env (atom nil)
          process (atom nil)
          stdin-writes (atom 0)
          lines (atom [])
          start! agent-processes/start!
          monitor (pm/create-progress-monitor {:max-total-ms 1234567})
          ;; The process prints "a", then reads a line from its stdin: it
          ;; prints "b" only if the held stdin is still open when "a" arrives.
          on-line (fn [line]
                    (swap! lines conj line)
                    (when (= "a" line)
                      (doto (.getOutputStream ^Process @process)
                        (.write (.getBytes "b\n"))
                        (.flush))))]
      (with-redefs [agent-processes/start! (fn [^ProcessBuilder builder]
                                             (reset! env (into {} (.environment builder)))
                                             (swap! starts conj {:directory (.directory builder)
                                                                 :command (vec (.command builder))})
                                             (reset! process (start! builder)))
                    subprocess/agent-env (constantly agent-env)
                    subprocess/write-process-stdin! (fn [& _] (swap! stdin-writes inc) nil)]
        (let [result ((sut/capsule-stream-exec-fn (capsule calls)) ["claude" "-p"] on-line
                      {:workdir "/workspace" :stdin "the prompt" :progress-monitor monitor})
              [[_ _ _ cmd opts]] (calls-of calls :exec-argv)
              [[_ _ _ _ remote text]] (calls-of calls :copy-to!)]
          (is (zero? (:exit result)))
          (is (= ["a" "b"] @lines))
          (is (= [{:directory nil :command ["sh" "-c" "printf 'a\\n'; read x; printf '%s\\n' \"$x\""]}] @starts))
          (is (zero? @stdin-writes))
          (is (= (into {} (System/getenv)) @env) "the runtime CLI gets the environment execute! has, KUBECONFIG included")
          (is (= "the prompt" text))
          (is (= ["sh" "-c" sut/run-in-workdir-reading "sh" "/workspace" remote "claude" "-p"] cmd))
          (is (= {:timeout-ms 1234567} opts) "the capsule deadline is the stream's own")
          (is (= 1234567 (:max-total-ms @monitor)) "and the host keeps it")))))
  (doseq [[label opts err copies] [["no exec argv from the executor" [:argv-result {:ok? false :error {:message "no pod"}}]
                                    (msg/t :capsule/exec-argv-failed {:reason "no pod"}) 0]
                                   ["a failed prompt copy" [:copy-result {:ok? false :error {:message "disk full"}}]
                                    (msg/t :capsule/prompt-copy-failed {:reason "disk full"}) 1]]]
    (testing (str "given " label " → a failed result, nothing starts on the host, and no prompt is left behind it")
      (let [starts (atom 0)
            calls (atom [])]
        (with-redefs [agent-processes/start! (fn [_] (swap! starts inc) (throw (ex-info "host start" {})))]
          (let [result ((sut/capsule-stream-exec-fn (apply capsule calls opts)) ["codex" "exec" "-"] identity {:stdin "p"})]
            (is (= [1 err true] [(:exit result) (:err result) (:not-started? result)]))
            (is (zero? @starts))
            (is (= copies (count (calls-of calls :copy-to!))) "the prompt is copied only once the argv is known")))))))

(deftest ^{:stratum 1} test-a-stream-with-no-deadline-gets-the-default-in-the-capsule
  (testing "given no monitor, or one with a nil or zero :max-total-ms → the exec argv carries the default deadline"
    (doseq [opts [{} {:progress-monitor (pm/create-progress-monitor {:max-total-ms nil})}
                  {:progress-monitor (pm/create-progress-monitor {:max-total-ms 0})}]]
      (let [calls (atom [])]
        ((sut/capsule-stream-exec-fn (capsule calls :argv-result {:ok? false :error {:message "stop"}}))
         ["claude" "-p"] identity opts)
        (is (= {:timeout-ms (stream-exec/default-max-total-ms)} (nth (first (calls-of calls :exec-argv)) 4))
            (pr-str (keys opts)))))))

(deftest ^{:stratum 1} test-a-stream-with-no-deadline-starts-and-ends-on-the-host
  (testing "given a monitor with a nil, zero or negative :max-total-ms → the stream runs to its end, the monitor gets the default"
    (doseq [ms [nil 0 -1]]
      (let [monitor (doto (pm/create-progress-monitor {:max-total-ms ms}) (swap! update :started-at - 5000))
            started (:started-at @monitor)
            lines   (atom [])
            result  ((sut/capsule-stream-exec-fn (capsule (atom []) :argv-result {:ok? true :data {:argv ["sh" "-c" "printf 'ok\\n'"]}}))
                     ["claude" "-p"] #(swap! lines conj %) {:progress-monitor monitor})]
        (is (= [0 ["ok"]] [(:exit result) @lines]) (pr-str ms))
        (is (= [(stream-exec/default-max-total-ms) started] ((juxt :max-total-ms :started-at) @monitor)) (pr-str ms))))))

(deftest ^{:stratum 1} test-a-capsule-stream-starts-no-host-network-monitor
  (let [monitors (atom 0)
        opts     {:backend-key :anthropic :network-monitor-opts {:probe-fn (constantly false)}}]
    (with-redefs [nnm/start-network-monitor! (fn [_] (swap! monitors inc) (fn []))]
      (testing "given a host stream with a :backend-key → the monitor starts"
        (stream-exec/stream-exec-fn ["sh" "-c" "true"] identity opts)
        (is (= 1 @monitors)))
      (testing "given a capsule stream with the same opts → it does not"
        (is (zero? (:exit ((sut/capsule-stream-exec-fn (capsule (atom []) :argv-result {:ok? true :data {:argv ["sh" "-c" "true"]}}))
                           ["claude" "-p"] identity opts))))
        (is (= 1 @monitors))))))

(deftest ^{:stratum 1} test-a-host-staging-failure-is-a-failed-result
  (testing "given a prompt the host cannot write → the cataloged failure, nothing run in the capsule or on the host"
    (let [stdin  (reify Object (toString [_] (throw (java.io.IOException. "disk full"))))
          err    (msg/t :capsule/prompt-copy-failed {:reason "java.io.IOException: disk full"})
          calls  (atom [])
          starts (atom 0)]
      (with-redefs [agent-processes/start! (fn [_] (swap! starts inc) (throw (ex-info "host start" {})))]
        (is (= [1 err true] ((juxt :exit :err :not-started?)
                             ((sut/capsule-exec-fn (capsule calls)) ["claude" "-p"] {:stdin stdin}))))
        (is (= [1 err true] ((juxt :exit :err :not-started?)
                             ((sut/capsule-stream-exec-fn (capsule calls)) ["claude" "-p"] identity {:stdin stdin})))))
      (is (= [] (calls-of calls :execute!) (calls-of calls :copy-to!)))
      (is (zero? @starts)))))

(deftest ^{:stratum 1} test-only-the-named-runtime-binary-keeps-this-process-environment
  (testing "given :runtime-exec → only a command that runs that binary keeps this process's environment and its stdin"
    (doseq [[runtime-exec env-of writes] [["/bin/sh" :host 0] ["podman" :agent 1] [nil :agent 1]]]
      (let [env (atom nil)
            stdin-writes (atom 0)
            start! agent-processes/start!]
        (with-redefs [agent-processes/start! (fn [^ProcessBuilder builder]
                                               (reset! env (into {} (.environment builder)))
                                               (start! builder))
                      subprocess/agent-env (constantly agent-env)
                      subprocess/write-process-stdin! (fn [& _] (swap! stdin-writes inc) nil)]
          (is (zero? (:exit (stream-exec/stream-exec-fn ["/bin/sh" "-c" "true"] identity
                                                        {:runtime-exec runtime-exec :stdin "p"}))))
          (is (= [({:host (into {} (System/getenv)) :agent agent-env} env-of) writes] [@env @stdin-writes])
              (pr-str runtime-exec)))))))

(deftest ^{:stratum 1} test-the-host-and-capsule-calls-share-one-limit
  (is (pos-int? (completion/default-exec-timeout-ms)))
  (testing "given the client defaults → the limit is their [:exec :default-timeout-ms]"
    (with-redefs [settings/client-default (fn [path] (when (= [:exec :default-timeout-ms] path) 777))]
      (is (= 777 (completion/default-exec-timeout-ms)))))
  (with-redefs [completion/default-exec-timeout-ms (constantly 4321)]
    (testing "given a capsule call → its execute! gets the limit"
      (let [calls (atom [])]
        ((sut/capsule-exec-fn (capsule calls)) ["claude" "-p" "x"])
        (is (= {:timeout-ms 4321} (nth (first (calls-of calls :execute!)) 4)))))
    (testing "given a host call → its process is stopped at the same limit"
      (let [stopped (atom nil)]
        (with-redefs-fn {#'llm-client/start-capture-process! (fn [& _] ::process)
                         #'llm-client/stop-capture-process! (fn [_ timeout-ms] (reset! stopped timeout-ms) {:exit 0})}
          #(llm-client/default-exec-fn ["true"]))
        (is (= 4321 @stopped))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-capsule-session-is-written-before-the-call-and-removed-after
  (doseq [kind [:buffered :streaming]]
    (testing (str "given a " (name kind) " call with a session → written, the prompt copied, the CLI, removed")
      (let [events (atom [])
            result (run-call kind (event-capsule events nil) events nil)]
        (is (= [[:write "system-1" {"system-prompt.txt" "the system"}] [:copy] [:cli] [:remove "system-1"]] @events))
        (is (zero? (:exit result)))))
    (doseq [[fail message] [[:write (msg/t :capsule/session-files-failed {:reason "disk full"})]
                            [:misplaced (msg/t :capsule/session-files-misplaced
                                               {:dir "/workspace/.session" :expected (session-dir "system-1")})]]]
      (testing (str "given a " (name kind) " call whose session is " (name fail) " → a failed result,"
                    " the CLI does not start, the session is removed")
        (let [events (atom [])
              result (run-call kind (event-capsule events fail) events fail)]
          (is (= [1 message true] [(:exit result) (:err result) (:not-started? result)]))
          (is (not-any? #{[:cli] [:copy]} @events))
          (is (= [:remove "system-1"] (last @events))))))
    (testing (str "given a " (name kind) " call that throws → the session is removed and the error propagates")
      (let [events (atom [])]
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"executor gone"
                              (run-call kind (event-capsule events :cli) events :cli)))
        (is (= [:remove "system-1"] (last @events)))))
    (testing (str "given a " (name kind) " call whose removal throws → the call's own result")
      (let [events (atom [])
            result (run-call kind (event-capsule events :remove) events :remove)]
        (is (= ["out" 0] [(:out result) (:exit result)]))
        (is (= [:remove "system-1"] (last @events)))))
    (doseq [k [:write-session-files! :remove-session-files! :session-dir]]
      (testing (str "given a " (name kind) " call with a session on a capsule with no " (name k) " → refused")
        (let [events (atom [])
              capsule (-> (event-capsule events nil)
                          (dissoc k)
                          (assoc :exec-argv (fn [_ _ _ _]
                                              (swap! events conj [:argv])
                                              {:ok? true :data {:argv ["true"]}})))
              result (run-call kind capsule events nil)]
          (is (= [1 (msg/t :capsule/session-files-unavailable {}) true]
                 [(:exit result) (:err result) (:not-started? result)]))
          (is (empty? @events) "nothing written, copied or run, and no exec argv asked for")))))
  (testing "given a removal that throws an Error → the Error propagates"
    (let [capsule (assoc (event-capsule (atom []) nil)
                         :remove-session-files! (fn [_ _ _] (throw (AssertionError. "broken"))))]
      (is (thrown? AssertionError ((sut/capsule-exec-fn capsule) ["claude" "-p"] {:capsule-session session})))))
  (testing "given a removal interrupted → the call's own result, and the thread still interrupted"
    (let [capsule (assoc (event-capsule (atom []) nil)
                         :remove-session-files! (fn [_ _ _] (throw (InterruptedException. "cancelled"))))
          result ((sut/capsule-exec-fn capsule) ["claude" "-p"] {:capsule-session session})
          ;; Read (and clear) the flag before `is`, which clears a pending interrupt.
          interrupted? (Thread/interrupted)]
      (is (= ["out" 0] [(:out result) (:exit result)]))
      (is interrupted? "the flag is set again")))
  (testing "given no session → none written or removed, and a capsule with no session functions runs it"
    (let [events (atom [])
          capsule (dissoc (event-capsule events nil) :write-session-files! :remove-session-files! :session-dir)]
      ((sut/capsule-exec-fn capsule) ["claude" "-p"] {:stdin "p"})
      (is (= [[:copy] [:cli]] @events))))
  (testing "the exec functions carry the capsule's session directory"
    (is (= session-dir (completion/capsule-session-dir (sut/capsule-exec-fn (event-capsule (atom []) nil)))))
    (is (= session-dir (completion/capsule-session-dir (sut/capsule-stream-exec-fn (event-capsule (atom []) nil)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.llm.capsule-exec-test)
  :leave-this-here)
