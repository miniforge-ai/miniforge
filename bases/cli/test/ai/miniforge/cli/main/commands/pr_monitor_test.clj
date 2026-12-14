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
(ns ai.miniforge.cli.main.commands.pr-monitor-test
  "Unit tests for pr-monitor-cmd's worklist-resume and fresh-monitor paths.

   Coverage:
     (a) resume path — worklist open PRs → monitor created and loop runs
     (b) resume path — all PRs pruned to empty → returns normally, no exit call
     (c) no-worklist path                  → shared/exit! 1
     (d) no-remote-url path                → shared/exit! 1
     (e) prune anomaly path                → shared/exit! 1
     (f) nil-author path                   → shared/exit! 1
     (g) fresh --author path               → run-monitor!, no work-list load
     (h) relative --repo                   → the monitor gets the canonical path
     (i) --approve-config                  → key names and program values printed, no monitor
   Both paths that start a monitor hand it a generate-fn, the
   --trusted-authors set and the operator logger; the LLM client is a
   mock, never the host's config."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.app-config :as app-config]
   [ai.miniforge.cli.config :as config]
   [ai.miniforge.cli.main.commands.pr-monitor :as sut]
   [ai.miniforge.cli.main.commands.pr-monitor-primitives :as prim]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.config.interface :as mf-config]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.logging.interface :as logging]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

;; Fixtures
(def ^{:stratum 0} ^:private cli-cfg
  {:default-self-author "miniforge[bot]"
   :min-poll-interval-s 5
   :max-poll-interval-s 3600})

(def ^{:stratum 0} ^:private open-pr-entry
  {:pr/url                 "https://github.com/org/repo/pull/42"
   :pr/number              42
   :pr/repo                "org/repo"
   :pr/added-at            (java.util.Date.)
   :pr/poll-interval       60
   :pr/abandon-after-hours 72})

(defn- ^{:stratum 0} exit-ex [code] (ex-info "exit!" {:code code}))

(defn- ^{:stratum 0} capturing-msgs
  "display/print-* stub that records every string."
  []
  (let [msgs (atom [])]
    {:msgs msgs :fn (fn [msg] (swap! msgs conj msg))}))

(defn- ^{:stratum 0} fake-monitor
  "Atom that mimics a monitor state atom with a populated poll-interval."
  []
  (atom {:config {:poll-interval-ms 60000}}))

(defn- ^{:stratum 0} mock-llm-client
  "context/create-llm-client stub: a mock client, so no test reads the
   host's LLM config."
  [& _]
  (llm/mock-client {:output "change-request"}))

(defn- ^{:stratum 0} noop-t
  "messages/t stub: returns a string embedding the key name so tests can
   check which key was used without loading the full message catalog."
  ([k]   (name k))
  ([k _] (name k)))

(defn- ^{:stratum 0} run-cmd
  "Call sut/pr-monitor-cmd, catching exit! exceptions. Returns the exit code
   when exit! was called, or nil for a normal return."
  [opts]
  (try
    (sut/pr-monitor-cmd opts)
    nil
    (catch clojure.lang.ExceptionInfo e
      (when (= "exit!" (ex-message e))
        (:code (ex-data e))))))

(deftest ^{:stratum 0} operator-logger-prints-warnings-on-stderr-test
  (testing "a fix refusal reaches the operator on stderr; info entries and stdout stay quiet"
    (let [err (java.io.StringWriter.)
          out (with-out-str
                (binding [*err* err]
                  (let [logger (prim/operator-logger)]
                    (logging/warn logger :pr-monitor :handler/worktree-dirty
                                  {:message "Not fixing: /repo has uncommitted changes"})
                    (logging/info logger :pr-monitor :handler/approval
                                  {:message "Approval received on PR #7"}))))]
      (is (str/includes? (str err) "[warn] pr-monitor/worktree-dirty - Not fixing: /repo"))
      (is (not (str/includes? (str err) "Approval")))
      (is (= "" out)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private sample-worklist
  {:worklist/repo-key   "abc123def456"
   :worklist/prs        [open-pr-entry]
   :worklist/updated-at (java.util.Date.)})

;; (d) No remote URL → exit 1
(deftest ^{:stratum 1} no-remote-url-exits-1-test
  (testing "exits 1 when git remote get-url origin fails"
    (let [{errors :msgs err-fn :fn} (capturing-msgs)]
      (with-redefs [sut/remote-origin-url     (constantly nil)
                    app-config/pr-monitor-config (constantly cli-cfg)
                    shared/exit!                 (fn [code] (throw (exit-ex code)))
                    display/print-error          err-fn
                    messages/t                   noop-t]
        (is (= 1 (run-cmd {:repo "/some/repo"}))))
      (is (= 1 (count @errors))))))

;; (c) No work-list on disk → exit 1
(deftest ^{:stratum 1} no-worklist-exits-1-test
  (testing "exits 1 when load-worklist returns a failure result"
    (let [{errors :msgs err-fn :fn} (capturing-msgs)]
      (with-redefs [sut/remote-origin-url        (constantly "https://github.com/org/repo.git")
                    app-config/pr-monitor-config    (constantly cli-cfg)
                    app-config/home-dir             (constantly "/fake/home")
                    pr-lifecycle/worklist-repo-key  (constantly "abc123def456")
                    pr-lifecycle/worklist-path      (constantly "/fake/path.edn")
                    pr-lifecycle/load-worklist      (fn [_] (schema/failure :worklist "not found"))
                    shared/exit!                    (fn [code] (throw (exit-ex code)))
                    display/print-error             err-fn
                    messages/t                      noop-t]
        (is (= 1 (run-cmd {:repo "/some/repo"}))))
      (is (= 1 (count @errors))))))

(deftest ^{:stratum 1} fresh-author-path-skips-worklist-test
  (testing "(g) --author starts a fresh monitor and never loads a work-list (Copilot #1209)"
    (let [loaded?           (atom false)
          monitor-opts-seen (atom nil)
          loop-author       (atom nil)
          mon               (fake-monitor)]
      (with-redefs [pr-lifecycle/load-worklist        (fn [_]
                                                        (reset! loaded? true)
                                                        (schema/failure :worklist "should not be called"))
                    pr-lifecycle/create-pr-monitor    (fn [opts] (reset! monitor-opts-seen opts) mon)
                    pr-lifecycle/run-pr-monitor-loop  (fn [_monitor author]
                                                        (reset! loop-author author)
                                                        {:comments-received 0})
                    pr-lifecycle/stop-pr-monitor-loop (fn [_] nil)
                    prim/operator-logger              (constantly ::operator-logger)
                    context/create-llm-client         mock-llm-client
                    config/load-config                (constantly {})
                    app-config/pr-monitor-config      (constantly cli-cfg)
                    display/print-info                (fn [_] nil)
                    display/print-error               (fn [_] nil)
                    messages/t                        noop-t
                    ;; gh is authenticated as another login than --author
                    process/sh                        (fn [& _] {:exit 0 :out "posting-bot\n" :err ""})]
        (run-cmd {:author "alice" :repo "/some/repo" :trusted-authors "jane, bob"}))
      (is (false? @loaded?) "fresh --author path must NOT load a work-list")
      (is (= "alice" @loop-author) "monitors the supplied author")
      (is (= "/some/repo" (:worktree-path @monitor-opts-seen)))
      (is (= "posting-bot" (:self-author @monitor-opts-seen))
          "its own replies are filtered by the login they are posted as")
      (is (fn? (:generate-fn @monitor-opts-seen)) "fixes need a generate-fn")
      (is (= #{"jane" "bob"} (:trusted-authors @monitor-opts-seen)))
      (is (= ::operator-logger (:logger @monitor-opts-seen)) "refusals reach the operator"))))

(deftest ^{:stratum 1} relative-repo-reaches-the-monitor-canonical-test
  (testing "(h) --repo relative to the cwd: the monitor, and so each fix session, gets the canonical path"
    (let [dir  (fs/canonicalize (fs/create-temp-dir {:prefix "pr-monitor-repo-"}))
          rel  (str (fs/relativize (fs/canonicalize (fs/cwd)) dir))
          seen (atom nil)]
      (with-redefs [pr-lifecycle/create-pr-monitor    (fn [opts] (reset! seen opts) (fake-monitor))
                    pr-lifecycle/run-pr-monitor-loop  (fn [& _] {:comments-received 0})
                    pr-lifecycle/stop-pr-monitor-loop (fn [_] nil)
                    prim/operator-logger              (constantly ::operator-logger)
                    context/create-llm-client         mock-llm-client
                    config/load-config                (constantly {})
                    app-config/pr-monitor-config      (constantly cli-cfg)
                    display/print-info                (fn [_] nil)
                    display/print-error               (fn [_] nil)
                    messages/t                        noop-t
                    process/sh                        (fn [& _] {:exit 0 :out "posting-bot\n" :err ""})]
        (run-cmd {:author "alice" :repo rel}))
      (is (not (fs/absolute? rel)))
      (is (= (str dir) (:worktree-path @seen))))))

;; (i) --approve-config
(deftest ^{:stratum 1} approve-config-prints-the-key-names-test
  (testing "(i) --approve-config: the checkout's git config is approved, each key printed with subsections as *, each program key with its value, and no monitor starts"
    (let [home    (fs/create-temp-dir {:prefix "pr-monitor-home-"})
          dir     (fs/create-temp-dir {:prefix "pr-monitor-repo-"})
          git-env (into {} (remove #(str/starts-with? (key %) "GIT_")) (System/getenv))
          {:keys [msgs] print-fn :fn} (capturing-msgs)
          started (atom false)]
      (try
        (process/sh {:dir (str dir) :env git-env} "git" "init" "-q")
        (process/sh {:dir (str dir) :env git-env} "git" "config" "url.https://u:fake-pass@host/.insteadOf" "fake")
        (spit (str (fs/path home "git-lfs")) "")
        (process/sh {:dir (str dir) :env git-env} "git" "config" "filter.x.process" (str (fs/path home "git-lfs") " filter-process"))
        (with-redefs [mf-config/miniforge-home       (constantly (str home))
                      pr-lifecycle/create-pr-monitor (fn [_] (reset! started true) (fake-monitor))
                      app-config/pr-monitor-config   (constantly cli-cfg)
                      shared/exit!                   (fn [code] (throw (exit-ex code)))
                      display/print-info             print-fn
                      display/print-error            print-fn
                      messages/t                     noop-t]
          (is (nil? (run-cmd {:approve-config true :repo (str dir)}))))
        (is (some #{"  url.*.insteadof"} @msgs))
        (is (some #{(str "  filter.x.process = " (fs/path home "git-lfs") " filter-process")} @msgs))
        (is (not-any? #(str/includes? % "fake-pass") @msgs))
        (is (not @started))
        (finally
          (fs/delete-tree home)
          (fs/delete-tree dir))))))

;------------------------------------------------------------------------------ Layer 2

;; (b) All PRs pruned → returns normally (exit 0 by default)
(deftest ^{:stratum 2} empty-worklist-after-prune-returns-normally-test
  (testing "prints status and returns without calling exit! when all PRs are closed"
    (let [{infos :msgs info-fn :fn}  (capturing-msgs)
          pruned-wl                   (assoc sample-worklist :worklist/prs [])]
      (with-redefs [sut/remote-origin-url        (constantly "https://github.com/org/repo.git")
                    app-config/pr-monitor-config    (constantly cli-cfg)
                    app-config/home-dir             (constantly "/fake/home")
                    pr-lifecycle/worklist-repo-key  (constantly "abc123def456")
                    pr-lifecycle/worklist-path      (constantly "/fake/path.edn")
                    pr-lifecycle/load-worklist      (fn [_] (schema/success :worklist sample-worklist))
                    pr-lifecycle/prune-closed-prs   (fn [_] pruned-wl)
                    shared/exit!                    (fn [code] (throw (exit-ex code)))
                    display/print-info              info-fn
                    display/print-error             (fn [_] nil)
                    messages/t                      noop-t]
        (is (nil? (run-cmd {:repo "/some/repo"})) "should return normally, not exit"))
      (is (some #(.contains % "monitor-worklist-empty") @infos)
          "should print the empty-worklist key"))))

;; (e) Prune returns anomaly → exit 1
(deftest ^{:stratum 2} prune-anomaly-exits-1-test
  (testing "exits 1 when prune-closed-prs returns an anomaly"
    (let [{errors :msgs err-fn :fn} (capturing-msgs)
          gh-fail                    (anomaly/anomaly :fault "gh cli failed" {})]
      (with-redefs [sut/remote-origin-url        (constantly "https://github.com/org/repo.git")
                    app-config/pr-monitor-config    (constantly cli-cfg)
                    app-config/home-dir             (constantly "/fake/home")
                    pr-lifecycle/worklist-repo-key  (constantly "abc123def456")
                    pr-lifecycle/worklist-path      (constantly "/fake/path.edn")
                    pr-lifecycle/load-worklist      (fn [_] (schema/success :worklist sample-worklist))
                    pr-lifecycle/prune-closed-prs   (fn [_] gh-fail)
                    shared/exit!                    (fn [code] (throw (exit-ex code)))
                    display/print-info              (fn [_] nil)
                    display/print-error             err-fn
                    messages/t                      noop-t]
        (is (= 1 (run-cmd {:repo "/some/repo"}))))
      (is (= 1 (count @errors))))))

;; (f) Author unresolvable → exit 1
(deftest ^{:stratum 2} nil-author-exits-1-test
  (testing "exits 1 when neither gh api user nor default-self-author yields an author"
    (let [{errors :msgs err-fn :fn} (capturing-msgs)]
      (with-redefs [sut/remote-origin-url        (constantly "https://github.com/org/repo.git")
                    app-config/pr-monitor-config    (constantly (dissoc cli-cfg :default-self-author))
                    app-config/home-dir             (constantly "/fake/home")
                    pr-lifecycle/worklist-repo-key  (constantly "abc123def456")
                    pr-lifecycle/worklist-path      (constantly "/fake/path.edn")
                    pr-lifecycle/load-worklist      (fn [_] (schema/success :worklist sample-worklist))
                    pr-lifecycle/prune-closed-prs   (fn [entry] entry)
                    ;; gh api user fails → resolve-author falls through to nil default
                    process/sh                      (fn [& _] {:exit 1 :out "" :err ""})
                    shared/exit!                    (fn [code] (throw (exit-ex code)))
                    display/print-info              (fn [_] nil)
                    display/print-error             err-fn
                    messages/t                      noop-t]
        (is (= 1 (run-cmd {:repo "/some/repo"}))))
      (is (= 1 (count @errors))))))

;; (a) Open PRs in worklist → monitor created and loop runs
(deftest ^{:stratum 2} resume-from-worklist-runs-monitor-test
  (testing "creates monitor with worklist-derived poll-interval and runs loop"
    (let [monitor-opts-seen (atom nil)
          loop-ran          (atom false)
          mon               (fake-monitor)]
      (with-redefs [sut/remote-origin-url          (constantly "https://github.com/org/repo.git")
                    app-config/pr-monitor-config      (constantly cli-cfg)
                    app-config/home-dir               (constantly "/fake/home")
                    pr-lifecycle/worklist-repo-key    (constantly "abc123def456")
                    pr-lifecycle/worklist-path        (constantly "/fake/path.edn")
                    pr-lifecycle/load-worklist        (fn [_] (schema/success :worklist sample-worklist))
                    pr-lifecycle/prune-closed-prs     (fn [entry] entry)
                    pr-lifecycle/create-pr-monitor    (fn [opts]
                                                        (reset! monitor-opts-seen opts)
                                                        mon)
                    pr-lifecycle/run-pr-monitor-loop  (fn [_monitor _author]
                                                        (reset! loop-ran true)
                                                        {:comments-received 0})
                    pr-lifecycle/stop-pr-monitor-loop (fn [_] nil)
                    prim/operator-logger              (constantly ::operator-logger)
                    context/create-llm-client         mock-llm-client
                    config/load-config                (constantly {})
                    ;; gh api user → return the configured default
                    process/sh                        (fn [& args]
                                                        (if (= ["gh" "api" "user" "--jq" ".login"]
                                                               (vec args))
                                                          {:exit 0 :out "miniforge[bot]" :err ""}
                                                          {:exit 1 :out "" :err ""}))
                    display/print-info                (fn [_] nil)
                    display/print-error               (fn [_] nil)
                    messages/t                        noop-t]
        (run-cmd {:repo "/some/repo"}))
      (is @loop-ran "should have called run-pr-monitor-loop")
      (is (some? @monitor-opts-seen) "should have called create-pr-monitor")
      (is (= "/some/repo" (:worktree-path @monitor-opts-seen)))
      (is (= (* 60 1000) (:poll-interval-ms @monitor-opts-seen))
          "poll-interval-ms should derive from the PR entry's :pr/poll-interval (60 s)")
      (is (fn? (:generate-fn @monitor-opts-seen)) "the resume path gets a generate-fn too")
      (is (= #{} (:trusted-authors @monitor-opts-seen)))
      (is (= ::operator-logger (:logger @monitor-opts-seen))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.cli.main.commands.pr-monitor-test)
  :leave-this-here)
