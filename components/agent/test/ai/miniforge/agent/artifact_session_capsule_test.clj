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
(ns ai.miniforge.agent.artifact-session-capsule-test
  "Tests for capsule-aware artifact sessions (N11 §6.3-6.4).
   Verifies with-session dispatches correctly between host and capsule modes."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest testing is]]
   [clojure.string :as str]
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.agent.capsule-session-support :as support]
   [ai.miniforge.dag-executor.result :as result])
  (:import
   [java.nio.file CopyOption Files]))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ helpers
(defn- ^{:stratum 0} delete-dir!
  "Recursively delete a directory tree."
  [path]
  (doseq [^java.io.File f (reverse (file-seq (io/file path)))]
    (.delete f)))

(defn- ^{:stratum 0} local-cat-exec!
  "Stub exec! that runs file reads (`cat '<path>' ...`, with a path quoted
   by shell-quote) in a local shell, so they read the local filesystem as
   they would read the capsule's. All other commands (mkdir, rm, git
   status, etc.) succeed with empty output. Used for tests that need a
   real workdir on disk without a live executor."
  [_executor _env-id cmd _opts]
  (if (str/starts-with? cmd "cat '")
    (let [{:keys [exit out err]} (shell/sh "sh" "-c" cmd)]
      {:ok?  true
       :data {:exit-code exit :stdout out :stderr err}})
    {:ok? true :data {:exit-code 0 :stdout "" :stderr ""}}))

;; run-session is private; accessed via ns-resolve for white-box testing.
(def ^{:stratum 0} ^:private run-session*
  @(ns-resolve 'ai.miniforge.agent.artifact-session 'run-session))

;; Mock executor infrastructure
(def ^{:stratum 0} ^:private capsule-workdir
  "/workspace")

(defn- ^{:stratum 0} mock-execute!
  "Mock executor that records commands and returns success."
  [log]
  (fn [_executor _env-id command & [_opts]]
    (swap! log conj command)
    (result/ok {:stdout "" :stderr "" :exit-code 0})))

(def ^{:stratum 0} ^:private capsule-boundary
  "The production boundary sentinel for the batched session-outputs read
   (misses, reads, artifact — artifact last), resolved from
   artifact-session's private var so the mock always frames stdout with
   the real boundary (white-box access, same pattern as run-session*)."
  @(ns-resolve 'ai.miniforge.agent.artifact-session 'capsule-output-boundary))

(def ^{:stratum 0} ^:private artifact-edn-stdout
  "{:code/id \"a1b2c3d4-e5f6-7890-abcd-ef1234567890\" :code/description \"test\"}")

;; with-session dispatch tests
(deftest ^{:stratum 0} with-session-local-mode-test
  (testing "local mode uses host session (same shape as with-artifact-session)"
    (let [context {:execution/mode :local}
          result (session/with-session context
                   (fn [session]
                     (is (string? (:mcp-config-path session)))
                     (is (string? (:artifact-path session)))
                     (is (nil? (:capsule? session)))
                     :llm-response))]
      (is (= :llm-response (:llm-result result)))
      (is (= :host (:session-mode result)))
      (is (nil? (:artifact result))))))

(deftest ^{:stratum 0} with-session-missing-mode-defaults-to-host-test
  (testing "missing :execution/mode falls through to host"
    (let [result (session/with-session {}
                   (fn [session]
                     (is (nil? (:capsule? session)))
                     :ok))]
      (is (= :host (:session-mode result))))))

;; Context cache dispatch tests
(deftest ^{:stratum 0} write-context-cache-for-session-host-test
  (testing "host session uses spit-based write"
    (let [s (session/create-session!)]
      (try
        (session/write-context-cache-for-session! s {"src/foo.clj" "(ns foo)"})
        (is (.exists (java.io.File. (str (:dir s) "/context-cache.edn"))))
        (finally
          (session/cleanup-session! s))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} capsule-cache-written
  "The context cache a capsule session writes for `files` and `evict`,
   read back from the heredoc of the one command it runs."
  [files evict]
  (let [log     (atom [])
        exec!   (mock-execute! log)
        session {:dir            "/workspace/.miniforge-session"
                 :capsule?       true
                 :exec!          exec!
                 :executor       :mock
                 :environment-id "env-test"
                 :workdir        capsule-workdir}]
    (session/write-context-cache-for-session! session files evict)
    (some-> (first @log) str/split-lines second edn/read-string)))

(defn- ^{:stratum 1} mock-execute-with-artifact!
  "Mock executor that records commands and returns artifact EDN for cat
   commands. The batched session-outputs read (the only command naming
   context-misses.edn) gets boundary-framed stdout with the artifact in
   the final segment; plain role-file cats get bare EDN."
  [log]
  (fn [_executor _env-id command & [_opts]]
    (swap! log conj command)
    (cond
      (and (string? command) (str/includes? command "context-misses.edn"))
      (result/ok {:stdout (str "\n" capsule-boundary "\n"
                               "\n" capsule-boundary "\n"
                               "\n" capsule-boundary "\n"
                               artifact-edn-stdout "\n")
                  :stderr ""
                  :exit-code 0})

      (and (string? command) (str/starts-with? command "cat ") (str/includes? command "artifact.edn"))
      (result/ok {:stdout artifact-edn-stdout
                  :stderr ""
                  :exit-code 0})

      (and (string? command) (str/starts-with? command "cat ") (str/includes? command "implement.edn"))
      (result/ok {:stdout "{:status :already-implemented :summary \"already there\"}"
                  :stderr ""
                  :exit-code 0})

      :else
      (result/ok {:stdout "" :stderr "" :exit-code 0}))))

(deftest ^{:stratum 1} write-context-cache-for-session-capsule-test
  (testing "capsule session uses executor-based write"
    (let [log (atom [])
          s {:dir "/workspace/.miniforge-session"
             :capsule? true
             :exec! (mock-execute! log)
             :executor :mock
             :environment-id "env-test"
             :workdir capsule-workdir}]
      (session/write-context-cache-for-session! s {"src/foo.clj" "(ns foo)"})
      (is (some #(.contains (str %) "context-cache.edn") @log)))))

(deftest ^{:stratum 1} write-capsule-context-cache-quotes-spaces-test
  (testing "write-capsule-context-cache! fully single-quotes a dir path containing spaces"
    ;; Regression for the unquoted write in write-capsule-context-cache!.
    ;; A bare space would split the path token when sh -c executes the cat heredoc.
    (let [log (atom [])
          dir "/tmp/My Session/.miniforge-session"
          s   {:dir            dir
               :capsule?       true
               :exec!          (mock-execute! log)
               :executor       :mock
               :environment-id "env-spaces"
               :workdir        "/tmp/My Session"}]
      (session/write-context-cache-for-session! s {"src/foo.clj" "(ns foo)"})
      (let [expected-prefix (str "cat > '" dir "/context-cache.edn'")]
        (is (some #(str/starts-with? (str %) expected-prefix) @log)
            (str "cat > command must start with fully-quoted path; got: " (vec @log)))))))

(deftest ^{:stratum 1} write-capsule-context-cache-quotes-dollar-sign-test
  (testing "write-capsule-context-cache! single-quotes prevent $-expansion in path"
    ;; Without quoting, a $ in a workdir path would be shell-expanded by the executor.
    (let [log (atom [])
          dir "/tmp/$SESSION/.miniforge-session"
          s   {:dir            dir
               :capsule?       true
               :exec!          (mock-execute! log)
               :executor       :mock
               :environment-id "env-dollar"
               :workdir        "/tmp/$SESSION"}]
      (session/write-context-cache-for-session! s {"src/bar.clj" "(ns bar)"})
      (let [expected-prefix (str "cat > '" dir "/context-cache.edn'")]
        (is (some #(str/starts-with? (str %) expected-prefix) @log)
            (str "cat > command must single-quote path containing $; got: " (vec @log)))))))

;; :explicit-workdir? flag and WARN suppression (artifact-warning-suppression PR)
(deftest ^{:stratum 1} create-capsule-session-sets-explicit-workdir-test
  (testing "create-capsule-session! always sets :explicit-workdir? true"
    ;; The 4-arity form accepts an inject execute-fn, so the test never
    ;; touches requiring-resolve or a live Docker executor.
    (let [dir (str (System/getProperty "java.io.tmpdir") "/caps-test-" (random-uuid))]
      (.mkdirs (io/file dir))
      (try
        (let [s (session/create-capsule-session! ::stub "env-1" dir local-cat-exec!)]
          (is (true? (:explicit-workdir? s))
              ":explicit-workdir? must be true so run-session scans worktree artifacts")
          (is (= dir (:workdir s)))
          (is (true? (:capsule? s))))
        (finally
          (delete-dir! dir))))))

(deftest ^{:stratum 1} capsule-worktree-artifact-suppresses-warn-test
  (testing "no WARN when .miniforge/plan.edn exists in capsule workdir (no MCP artifact)"
    (let [dir       (str (System/getProperty "java.io.tmpdir") "/caps-warn-" (random-uuid))
          plan-file (io/file dir ".miniforge" "plan.edn")]
      (.mkdirs (.getParentFile plan-file))
      (try
        (let [session {:workdir           dir
                       :explicit-workdir? true
                       :capsule?          true
                       ;; artifact-path does NOT exist → read-capsule-artifact returns nil
                       :artifact-path     (str dir "/.miniforge-session/artifact.edn")
                       :exec!             local-cat-exec!
                       :executor          ::stub
                       :environment-id    "env-1"}
              err    (java.io.StringWriter.)
              result (binding [*err* err]
                       (run-session* session
                                     ;; The session writes a minimal parseable
                                     ;; plan artifact to the capsule workdir
                                     (fn [_session]
                                       (spit plan-file "{:plan/summary \"stub\" :plan/tasks []}")
                                       :ok)
                                     session/read-capsule-session-outputs
                                     (constantly nil)   ; cleanup noop
                                     :capsule))]
          (is (not (str/includes? (str err) "WARN: no artifact found"))
              "WARN must be suppressed when worktree artifact covers the missing MCP file")
          (is (contains? (:worktree-artifacts result) :plan)
              "worktree-artifacts must include :plan from .miniforge/plan.edn"))
        (finally
          (delete-dir! dir))))))

(deftest ^{:stratum 1} capsule-warn-fires-when-both-sources-absent-test
  (testing "WARN fires when both MCP artifact and all worktree artifacts are absent"
    (let [dir     (str (System/getProperty "java.io.tmpdir") "/caps-nowarn-" (random-uuid))]
      (.mkdirs (io/file dir))
      (try
        (let [session {:workdir           dir
                       :explicit-workdir? true
                       :capsule?          true
                       :artifact-path     (str dir "/.miniforge-session/artifact.edn")
                       :exec!             local-cat-exec!
                       :executor          ::stub
                       :environment-id    "env-2"}
              err    (java.io.StringWriter.)]
          (binding [*err* err]
            (run-session* session
                          (constantly :ok)
                          session/read-capsule-session-outputs
                          (constantly nil)
                          :capsule))
          ;; Both sources absent → WARN must have been written
          (is (str/includes? (str err) "WARN: no artifact found")
              "WARN must fire when both MCP and worktree artifacts are absent")
          (is (not (str/includes? (str err) "could not read role file"))
              "a missing role file is absent, not a failed read"))
        (finally
          (delete-dir! dir))))))

(deftest ^{:stratum 1} capsule-role-file-with-unread-baseline-is-not-written-test
  (testing "an unchanged role file whose pre-session read failed is not the session's"
    ;; A failed read must not look like a missing file: the earlier
    ;; session's implement.edn would then count as written by this one.
    (let [dir       (str (System/getProperty "java.io.tmpdir") "/caps-unread-" (random-uuid))
          implement (io/file dir ".miniforge" "implement.edn")
          failed    (atom false)
          exec!     (fn [executor env-id cmd opts]
                      (if (and (str/includes? cmd "implement.edn") (compare-and-set! failed false true))
                        (result/err :exec-failed "container not ready")
                        (local-cat-exec! executor env-id cmd opts)))]
      (.mkdirs (.getParentFile implement))
      (spit implement "{:code/summary \"an earlier session's\" :code/files []}")
      (try
        (let [session {:workdir           dir
                       :explicit-workdir? true
                       :capsule?          true
                       :artifact-path     (str dir "/.miniforge-session/artifact.edn")
                       :exec!             exec!
                       :executor          ::stub
                       :environment-id    "env-3"}
              err    (java.io.StringWriter.)
              result (binding [*err* err]
                       (run-session* session
                                     (constantly :ok)
                                     session/read-capsule-session-outputs
                                     (constantly nil)
                                     :capsule))]
          (is (true? @failed) "the pre-session read of implement.edn failed")
          (is (not (contains? (:worktree-artifacts result) :implement))
              "without a baseline, the unchanged file is not the session's output")
          (is (str/includes? (str err) "WARN: could not read role file")
              "the failed read is logged"))
        (finally
          (delete-dir! dir))))))

(deftest ^{:stratum 1} capsule-role-file-in-unsearchable-dir-is-not-written-test
  (testing "a role file in a .miniforge/ that cannot be searched is not the session's"
    ;; `test ! -e` also succeeds when it cannot search the directory. Read
    ;; as missing, an earlier session's implement.edn would count as
    ;; written once the directory could be searched again. A .miniforge
    ;; that is a plain file cannot be searched by any user, root included,
    ;; so the session body puts the earlier session's directory in its
    ;; place.
    (let [dir       (str (System/getProperty "java.io.tmpdir") "/caps-noexec-" (random-uuid))
          roles     (io/file dir ".miniforge")
          parked    (io/file (str dir "-earlier") ".miniforge")
          implement (io/file roles "implement.edn")
          unpark!   (fn [& _]
                      (io/delete-file roles)
                      (Files/move (.toPath parked) (.toPath roles) (make-array CopyOption 0))
                      :ok)]
      (.mkdirs parked)
      (.mkdirs (io/file dir))
      (spit (io/file parked "implement.edn") "{:code/summary \"an earlier session's\" :code/files []}")
      (spit roles "")
      (try
        (is (not (.exists implement)) "File.exists reads the role file as missing")
        (let [session {:workdir           dir
                       :explicit-workdir? true
                       :capsule?          true
                       :artifact-path     (str dir "/.miniforge-session/artifact.edn")
                       :exec!             local-cat-exec!
                       :executor          ::stub
                       :environment-id    "env-4"}
              err    (java.io.StringWriter.)
              result (binding [*err* err]
                       (run-session* session
                                     unpark!
                                     session/read-capsule-session-outputs
                                     (constantly nil)
                                     :capsule))]
          (is (.exists implement) "the session body put the earlier session's file in place")
          (is (not (contains? (:worktree-artifacts result) :implement))
              "without a baseline, the unchanged file is not the session's output")
          (is (str/includes? (str err) "WARN: could not read role file")
              "the failed read is logged"))
        (finally
          (delete-dir! dir)
          (delete-dir! (.getParent parked)))))))

(deftest ^{:stratum 1} shell-commands-quote-paths-with-spaces-test
  (testing "lifecycle commands single-quote workdir paths containing spaces"
    ;; Regression for the five unquoted-path sites fixed in this PR.
    ;; A bare space in a workdir (common on macOS: ~/Documents/My Project/…)
    ;; would cause the shell to split the path into separate tokens.
    (let [log     (atom [])
          exec!   (mock-execute! log)
          workdir "/tmp/My Project"
          context (merge {:execution/mode           :governed
                          :execution/executor       :mock
                          :execution/environment-id "env-quote"
                          :execution/worktree-path  workdir
                          :execution/execute-fn     exec!}
                         (support/session-files-context (atom [])))]
      (session/with-session context (constantly :done))
      ;; Every recorded command that embeds the workdir must wrap it in
      ;; single-quotes.  An unquoted space would be split by sh -c.
      (doseq [cmd @log]
        (when (str/includes? cmd workdir)
          (is (str/includes? cmd (str "'" workdir))
              (str "workdir not quoted in command: " cmd)))))))

(deftest ^{:stratum 1} with-session-governed-mode-test
  (testing "governed mode with executor uses capsule session"
    (let [log (atom [])
          exec! (mock-execute! log)
          context (merge {:execution/mode :governed
                          :execution/executor :mock-executor
                          :execution/environment-id "env-123"
                          :execution/worktree-path capsule-workdir
                          :execution/execute-fn exec!}
                         (support/session-files-context (atom [])))
          result (session/with-session context
                   (fn [session]
                     (is (true? (:capsule? session)))
                     (is (str/starts-with? (:dir session) "/tmp/miniforge-artifacts-"))
                     (is (= :mock-executor (:executor session)))
                     :capsule-response))]
      (is (= :capsule-response (:llm-result result)))
      (is (= :capsule (:session-mode result)))
      (is (nil? (:context-misses result)))
      (is (map? (:pre-session-snapshot result)))
      ;; Should have executed mkdir, config writes, and cleanup
      (is (pos? (count @log))))))

(deftest ^{:stratum 1} with-session-governed-cleanup-on-exception-test
  (testing "capsule session cleans up even on exception"
    (let [log   (atom [])
          calls (atom [])
          exec! (mock-execute! log)
          context (merge {:execution/mode :governed
                          :execution/executor :mock
                          :execution/environment-id "env-789"
                          :execution/worktree-path capsule-workdir
                          :execution/execute-fn exec!}
                         (support/session-files-context calls))]
      (is (thrown? Exception
            (session/with-session context
              (fn [_session]
                (throw (ex-info "test error" {}))))))
      (is (some #(str/starts-with? % "rm -rf '/tmp/miniforge-artifacts-") @log))
      (is (= :remove (first (last @calls)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} with-session-governed-reads-artifact-test
  (testing "governed mode reads and parses artifact from capsule"
    (let [log (atom [])
          exec! (mock-execute-with-artifact! log)
          context (merge {:execution/mode :governed
                          :execution/executor :mock
                          :execution/environment-id "env-456"
                          :execution/worktree-path capsule-workdir
                          :execution/execute-fn exec!}
                         (support/session-files-context (atom [])))
          result (session/with-session context
                   (fn [_session] :done))]
      (is (some? (:artifact result)))
      (is (uuid? (:code/id (:artifact result)))))))

(deftest ^{:stratum 2} read-capsule-artifact-quotes-spaces-in-path-test
  (testing "read-capsule-artifact single-quotes an artifact path containing spaces"
    ;; Regression for the unquoted read-capsule-artifact site.
    ;; A space in :artifact-path causes sh -c to split the path token without quoting.
    (let [log           (atom [])
          artifact-path "/tmp/My Workspace/.miniforge-session/artifact.edn"
          s {:artifact-path artifact-path
             :capsule?       true
             :exec!          (mock-execute-with-artifact! log)
             :executor       :mock
             :environment-id "env-quote-artifact"
             :workdir        "/tmp/My Workspace"}]
      (session/read-capsule-artifact s)
      (let [expected (str "cat '" artifact-path "'")]
        (is (some #(= (str %) expected) @log)
            (str "cat command must fully quote artifact path; got: " (vec @log)))))))

;; UUID parsing in capsule artifact
(deftest ^{:stratum 2} read-capsule-artifact-parses-uuids-test
  (testing "UUID strings are converted to java.util.UUID"
    (let [log (atom [])
          s {:artifact-path "/workspace/.miniforge-session/artifact.edn"
             :capsule? true
             :exec! (mock-execute-with-artifact! log)
             :executor :mock
             :environment-id "env-uuid"
             :workdir capsule-workdir}
          artifact (session/read-capsule-artifact s)]
      (is (some? artifact))
      (is (uuid? (:code/id artifact))))))

(deftest ^{:stratum 2} read-capsule-worktree-artifact-test
  (testing "reads .miniforge/<role>.edn from inside the capsule worktree"
    (let [log (atom [])
          s {:capsule? true
             :exec! (mock-execute-with-artifact! log)
             :executor :mock
             :environment-id "env-role"
             :workdir capsule-workdir}
          artifact (session/read-capsule-worktree-artifact s :implement)]
      (is (= :already-implemented (:status artifact)))
      (is (= "already there" (:summary artifact))))))

(deftest ^{:stratum 2} test-a-capsule-cache-write-carries-the-evicted-paths
  (testing "given a body and an evicted path → the capsule's cache file holds both"
    (is (= {:files {"src/foo.clj" "(ns foo)"} :evict ["src/cut.clj"]}
           (capsule-cache-written {"src/foo.clj" "(ns foo)"} ["src/cut.clj"]))))
  (testing "given only an evicted path → the capsule's cache file holds no bodies and evicts it"
    (is (= {:files {} :evict ["src/cut.clj"]}
           (capsule-cache-written {} ["src/cut.clj"])))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.agent.artifact-session-capsule-test)

  :leave-this-here)
