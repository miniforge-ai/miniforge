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
(ns ai.miniforge.cli.main.commands.pr-monitor-agent-test
  "The PR monitor's generate-fn answers both ways the monitor calls it,
   its fixes pass the fix loop's gates before a commit, and
   --trusted-authors parses to a set of logins."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.agent.implementer.session :as impl-session]
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.cli.main.commands.pr-monitor-agent :as sut]
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-trust :as fix-trust]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.pr-lifecycle.monitor-budget :as budget]
   [ai.miniforge.pr-lifecycle.monitor-fix-guard :as fix-guard]
   [ai.miniforge.pr-lifecycle.monitor-handlers :as handlers]
   [ai.miniforge.pr-lifecycle.monitor-state :as state]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} with-temp-home
  "clojure.test fixture: the miniforge home is a fresh temp dir during
   the test, so the fix loop's approved configurations and quarantines
   are never written under the real one."
  [f]
  (let [home (str (fs/create-temp-dir {:prefix "pr-monitor-home-"}))]
    (try
      (with-redefs [config/miniforge-home (constantly home)]
        (f))
      (finally (fs/delete-tree home)))))

(defn- ^{:stratum 0} generate-fn
  "monitor-generate-fn with `client` for both fixes and prompts."
  [client]
  (sut/monitor-generate-fn client client))

(defn- ^{:stratum 0} echo-invoke
  "agent/invoke stub: a success whose artifact is the task and context
   the implementer was called with."
  [_agent task ctx]
  {:status :success :artifact {:task task :ctx ctx} :metrics {:tokens 1}})

(defn- ^{:stratum 0} git!
  "Run git in `dir` with hooks and signing off, so the host's git config
   cannot fail a fixture commit."
  [dir & args]
  (apply shell/sh "git" "-c" "core.hooksPath=/dev/null" "-c" "commit.gpgsign=false"
         "-c" "user.email=test@test" "-c" "user.name=test" "-C" dir args))

(defn- ^{:stratum 0} session-writing
  "implementer-session stub that writes `files` (path to content) into
   `worktree`, as an agent's tool calls would, then runs `then`, and
   reports success with no text, so no submission retry runs."
  ([worktree files] (session-writing worktree files (fn [])))
  ([worktree files then]
   (fn [& _]
     (doseq [[path content] files]
       (io/make-parents (io/file worktree path))
       (spit (io/file worktree path) content))
     (then)
     {:success true :content "" :tokens 1})))

(defn- ^{:stratum 0} fsmonitor-hook!
  "[hook marker]: an fsmonitor hook in a new temp dir that creates
   `marker` there and fails, so git falls back to a full scan."
  []
  (let [dir (fs/create-temp-dir {:prefix "fsmonitor-"})
        hook (str (fs/path dir "hook"))
        marker (str (fs/path dir "ran"))]
    (spit hook (str "#!/bin/sh\ntouch '" marker "'\nexit 1\n"))
    (fs/set-posix-file-permissions hook "rwx------")
    [hook marker]))

(deftest ^{:stratum 0} parse-trusted-authors-test
  (testing "comma-separated logins become a set; blanks and repeats drop"
    (is (= #{"jane" "bob"} (sut/parse-trusted-authors "jane, bob,,jane"))))
  (testing "an absent flag trusts no extra logins"
    (is (= #{} (sut/parse-trusted-authors nil)))))

(deftest ^{:stratum 0} http-prompts-get-the-policy-model-test
  (testing "anthropic-api with no llm.model: prompts carry the agent policy's model"
    (let [seen (atom nil)]
      (with-redefs [config/load-merged-config (constantly {:llm {:backend :anthropic-api}})
                    context/create-llm-client (fn [& _] (llm/create-client {:backend :anthropic-api}))
                    llm/chat (fn [client _] (reset! seen client) {:success true :content "question"})]
        (is (= "question" ((:generate-fn (sut/monitor-agent-opts {})) "classify this")))
        (is (= :anthropic-api (llm/client-backend @seen)))
        (is (not (str/blank? (llm/client-model @seen))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} head-sha
  "The commit `dir` has checked out."
  [dir]
  (str/trim (:out (git! dir "rev-parse" "HEAD"))))

(defn- ^{:stratum 1} head-paths
  "The paths the commit `dir` has checked out changed."
  [dir]
  (str/split-lines (str/trim (:out (git! dir "show" "--name-only" "--format=" "HEAD")))))

(defn- ^{:stratum 1} repo!
  "A temp git repository with `files` (path to content) committed, its
   git configuration approved as a new monitor approves it. The host's
   global excludes file is not read."
  [files]
  (let [dir (str (fs/create-temp-dir {:prefix "pr-monitor-fix-"}))]
    (git! dir "init" "-q")
    (git! dir "config" "core.excludesFile" "/dev/null")
    ;; The fix loop's own commits read the repository's config.
    (git! dir "config" "user.email" "test@test")
    (git! dir "config" "user.name" "test")
    (git! dir "config" "commit.gpgsign" "false")
    (doseq [[path content] files]
      (io/make-parents (io/file dir path))
      (spit (io/file dir path) content))
    (git! dir "add" "-A")
    (git! dir "commit" "-q" "-m" "base")
    (fix-trust/adopt! dir)
    dir))

(defn- ^{:stratum 1} fix!
  "One change-request fix in `worktree` through the monitor's generate-fn,
   with an implementer session that writes `files`. Returns the paths of
   the fix artifact's files."
  [worktree files]
  (with-redefs [impl-session/invoke-implementer-session (session-writing worktree files)]
    (->> ((generate-fn (llm/mock-client {}))
          {:task/id "t" :task/type :fix :description "Rename foo"}
          {:worktree-path worktree :execution/worktree-path worktree})
         :artifact :code/files (mapv :path))))

(defn- ^{:stratum 1} loop-fix!
  "One review fix through the fix loop in `worktree`, with the monitor's
   generate-fn, an implementer session that writes `files` and then runs
   `then`, and a push that only sets `pushed`. Branch fix/x and its tip
   on origin are `worktree`'s HEAD. Returns the fix loop's result."
  [worktree files pushed & [then]]
  (git! worktree "branch" "-f" "fix/x")
  (with-redefs [impl-session/invoke-implementer-session (session-writing worktree files (or then (fn [])))
                fix-head/remote-tip (constantly {:sha (str/trim (:out (git! worktree "rev-parse" "HEAD")))})
                release/push-commit! (fn [& _] (reset! pushed true) {:success? true})]
    (pr-lifecycle/run-fix-loop {:task/id (random-uuid)} {:pr/id 1 :pr/branch "fix/x"}
                               {:type :review-changes} (generate-fn (llm/mock-client {})) {}
                               :worktree-path worktree :max-attempts 1)))

(deftest ^{:stratum 1} prompt-arity-returns-model-text-test
  (testing "one argument, completion-only backend: the monitor gets the model's text"
    (with-redefs [llm/client-backend (constantly :anthropic-api)]
      (is (= "change-request"
             ((generate-fn (llm/mock-client {:output "change-request"})) "classify this"))))))

(deftest ^{:stratum 1} prompt-arity-returns-nil-on-failure-test
  (testing "a failed model call yields nil, which the classifier treats as no answer"
    (with-redefs [llm/client-backend (constantly :anthropic-api)]
      (is (nil? ((generate-fn (llm/mock-client {:output "boom" :exit 1})) "classify this"))))))

(deftest ^{:stratum 1} prompt-arity-skips-agent-backends-test
  (testing "one argument, agent backend: nil, and the agent is never called"
    (let [called (atom false)]
      (with-redefs [llm/chat (fn [& _] (reset! called true) {:success true :content "x"})]
        (doseq [backend [:claude :codex :cursor :opencode]]
          (with-redefs [llm/client-backend (constantly backend)]
            (is (nil? ((generate-fn (llm/mock-client {})) "classify this")) (name backend)))))
      (is (false? @called)))))

(deftest ^{:stratum 1} task-arity-runs-the-implementer-test
  (testing "two arguments: one implementer session gets the fix task, its prompt as :task/description"
    (with-redefs [agent/invoke echo-invoke]
      (let [task {:task/id "t" :task/type :fix :description "Address review feedback"}
            result ((generate-fn (llm/mock-client {})) task {:worktree-path "/repo"})]
        (is (= (assoc task :task/description "Address review feedback")
               (get-in result [:artifact :task])))
        (is (= "/repo" (get-in result [:artifact :ctx :worktree-path])))
        (is (= 1 (:tokens result)))))))

(deftest ^{:stratum 1} fix-session-runs-in-the-monitor-worktree-test
  (testing "a change request's implementer session is created in the monitor's worktree, not the process's cwd"
    (let [worktree (System/getProperty "java.io.tmpdir")
          workdir (atom :not-created)
          monitor (atom {:config {:worktree-path worktree :generate-fn (generate-fn (llm/mock-client {}))}})]
      ;; The stubbed session stops the attempt before the agent runs or anything is written.
      ;; The temp dir is no repository, so admission is stubbed too.
      (with-redefs [fix-trust/admission-refusal! (constantly nil)
                    fix-guard/checked-out-branch (constantly {:branch "feat/x" :sha "c1"})
                    fix-guard/dirty? (constantly false)
                    fix-head/remote-tip (constantly {:sha "c1"})
                    fix-head/state (constantly {:head "c1" :branch "c1"})
                    state/get-or-create-budget (fn [_ pr-number] (budget/create-budget pr-number {}))
                    state/change-budget! (fn [_ _ pr-budget f & _] (f pr-budget))
                    session/create-session! (fn [opts] (reset! workdir (:workdir opts)) (throw (ex-info "stop" {})))]
        (handlers/handle-change-request monitor {:pr/number 7 :pr/branch "feat/x" :pr/sha "c1"}
                                        {:comment {:comment/id 1 :comment/body "Rename foo"}}))
      (is (= worktree @workdir)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} tracked-agent-configs-keep-their-bytes-test
  (testing "tracked .cursor/mcp.json and .codex/config.toml come back byte for byte, so a no-op fix collects nothing"
    (let [configs {".cursor/mcp.json" "{\"mcpServers\":{\"docs\":{\"command\":\"docs-mcp\"}}}"
                   ".codex/config.toml" "model = \"o3\""}
          worktree (repo! configs)]
      (is (= [] (fix! worktree {})))
      (is (= configs (into {} (for [path (keys configs)] [path (slurp (io/file worktree path))]))))
      (is (= "" (:out (git! worktree "status" "--porcelain")))))))

(deftest ^{:stratum 2} role-file-already-in-the-worktree-is-not-the-fix-test
  (testing "a .miniforge/implement.edn already in the worktree, ignored by git, is not read as the fix's result and stays"
    (let [worktree (repo! {".gitignore" ".miniforge/\n"})
          role-file (io/file worktree ".miniforge" "implement.edn")
          leftover (pr-str {:status :already-implemented :summary "Nothing to change"})]
      (io/make-parents role-file)
      (spit role-file leftover)
      (is (= ["fix.txt"] (fix! worktree {"fix.txt" "fixed"})))
      (is (= leftover (slurp role-file)))
      (testing "; one the fix rewrites is read as its result, then put back"
        (is (= ["b.txt"] (fix! worktree {".miniforge/implement.edn"
                                         (pr-str {:code/files [{:path "b.txt" :content "b" :action :create}]})})))
        (is (= leftover (slurp role-file)))))))

(deftest ^{:stratum 2} role-file-submissions-leave-the-worktree-clean-test
  (testing ".miniforge/ not ignored: two fixes submitted through .miniforge/implement.edn commit only their file and leave the worktree clean"
    (let [worktree (repo! {"README" "base"})
          pushed (atom false)]
      (doseq [path ["a.txt" "b.txt"]]
        (let [submission (pr-str {:code/files [{:path path :content "fixed\n" :action :create}]})
              result (loop-fix! worktree {path "fixed\n" ".miniforge/implement.edn" submission} pushed)]
          (is (:success? result) path)
          (is (= [path] (head-paths worktree)) path)
          (is (not (fix-guard/dirty? worktree)) path))))))

(deftest ^{:stratum 2} fix-session-ignores-inherited-repository-env-test
  (testing "GIT_DIR, GIT_WORK_TREE and GIT_INDEX_FILE of another repository: the fix is collected from its worktree"
    (let [worktree (repo! {"README" "fix"})
          other (repo! {"README" "other"})
          _ (spit (io/file other "elsewhere.txt") "not this fix")
          ;; The JVM's environment cannot change, so the binding stands in
          ;; for it: every sh call without :env starts from *sh-env*.
          inherited (assoc (into {} (System/getenv))
                           "GIT_DIR" (str other "/.git")
                           "GIT_WORK_TREE" other
                           "GIT_INDEX_FILE" (str other "/.git/index"))]
      (is (= ["fix.txt"] (shell/with-sh-env inherited (fix! worktree {"fix.txt" "fixed"})))))))

(deftest ^{:stratum 2} fix-holding-a-credential-is-not-committed-test
  (testing "a fix file with an AWS access key id fails the secret gate: nothing is committed or pushed"
    (let [worktree (repo! {"README" "base"})
          head (head-sha worktree)
          pushed (atom false)
          ;; Split, so that this source does not itself hold the key.
          key-id (str "AKIA" "IOSFODNN7EXAMPLE")
          result (loop-fix! worktree {"settings.py" (str "AWS_ACCESS_KEY_ID = \"" key-id "\"\n")} pushed)]
      (is (false? (:success? result)))
      (is (= head (head-sha worktree)))
      (is (false? @pushed)))))

(deftest ^{:stratum 2} git-reads-nothing-after-a-session-changes-the-config-test
  (testing "a session sets core.fsmonitor: refused, and no git command reads the worktree after the session"
    (let [worktree (repo! {"README" "base"})
          [hook marker] (fsmonitor-hook!)
          head (head-sha worktree)
          pushed (atom false)
          done (atom false)
          after (atom [])
          sh shell/sh
          result (with-redefs [shell/sh (fn [& args]
                                          (when @done (swap! after conj (vec args)))
                                          (apply sh args))]
                   (loop-fix! worktree {"fix.txt" "fixed"} pushed
                              #(do (git! worktree "config" "core.fsmonitor" hook)
                                   (reset! done true))))]
      (is (= :fix-git-config-changed (:reason result)))
      (is (= [] @after))
      (is (not (fs/exists? marker)))
      (is (= head (head-sha worktree)))
      (is (false? @pushed)))))

(deftest ^{:stratum 2} an-approved-fsmonitor-never-runs-in-the-session-test
  (testing "core.fsmonitor in the approved config: the implementer's git status and diff do not run it"
    (let [worktree (repo! {"README" "base"})
          [hook marker] (fsmonitor-hook!)
          pushed (atom false)]
      (git! worktree "config" "core.fsmonitor" hook)
      (fix-trust/approve! worktree)
      (is (:success? (loop-fix! worktree {"fix.txt" "fixed"} pushed)))
      (is (true? @pushed))
      (is (not (fs/exists? marker))))))

(use-fixtures :each with-temp-home)
