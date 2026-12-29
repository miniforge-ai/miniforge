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
(ns ai.miniforge.phase-software-factory.release-file-scan-test
  "Release's working-tree scan must report a failed `git status` as a
   failure, not as an empty diff. Before this, a non-zero exit, an
   executor error, or a throw all came back as `[]`, release raised the
   terminal `:release/zero-files`, and git's error was lost."
  (:require
   [clojure.test :refer [deftest testing is use-fixtures]]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [babashka.fs :as fs]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.phase-software-factory.capsule-reads-config :as capsule-reads]
   [ai.miniforge.phase-software-factory.release]
   [ai.miniforge.phase-software-factory.release-worktree]
   [ai.miniforge.phase-software-factory.release-test-support :refer [with-no-host-token]]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.release-executor.interface :as release-executor])
  (:import
   (java.util Arrays Base64)))

(use-fixtures :each with-no-host-token)

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} with-non-repo-dir
  "Call `f` with a fresh temp directory that is not inside any git
   repository. Asserts that precondition first, so a temp dir that git
   resolves to an enclosing repo fails loudly instead of passing."
  [f]
  (let [dir (str (fs/create-temp-dir {:prefix "release-scan-"}))]
    (try
      (is (not (zero? (:exit (shell/sh "git" "rev-parse" "--git-dir" :dir dir))))
          "fixture precondition: temp dir must not be inside a git repo")
      (f dir)
      (finally
        (fs/delete-tree dir)))))

(defn ^{:stratum 0} scan-local
  [root-path]
  (#'ai.miniforge.phase-software-factory.release-worktree/git-dirty-files root-path))

(defn ^{:stratum 0} scan-capsule
  [execute-fn root-path]
  (#'ai.miniforge.phase-software-factory.release-worktree/git-dirty-files-capsule
   execute-fn :mock-executor "env-1" root-path))

(defn ^{:stratum 0} stub-execute-fn
  "Executor stub: `responses` maps a command prefix (\"git status\", or
   \"sh -c\" for the capsule reader's guarded read) to the result `execute!`
   returns for it."
  [responses]
  (fn [_executor _env-id command _opts]
    (some (fn [[prefix result]]
            (when (str/starts-with? command prefix) result))
          responses)))

(defn ^{:stratum 0} head-b64
  "The first `n` bytes of `content` (a string's UTF-8, or bytes) in base64,
   as the capsule reader's `head -c n` returns them."
  [content n]
  (let [^bytes b (if (string? content) (.getBytes ^String content "UTF-8") content)]
    (.encodeToString (Base64/getEncoder) (Arrays/copyOf b (int (min (alength b) n))))))

(defn ^{:stratum 0} local-sh-execute-fn
  "Executor stand-in that runs a string command with `sh -c` in the
   workdir, as the OCI and Kubernetes executors do inside a capsule."
  [_executor _env-id command {:keys [workdir]}]
  (let [{:keys [exit out err]} (shell/sh "sh" "-c" command :dir workdir)]
    {:ok? true :data {:exit-code exit :stdout out :stderr err}}))

(def ^{:stratum 0} names-git-quotes
  "File names `git status` without -z prints in C-style quotes."
  ["a b.clj" "\u00e9t\u00e9.clj"])

(defn ^{:stratum 0} with-repo-holding
  "Call `f` with a fresh git repository whose working tree holds an
   untracked `<name>` file (content `content of <name>`) per name."
  [names f]
  (let [dir (str (fs/create-temp-dir {:prefix "release-scan-repo-"}))]
    (try
      (shell/sh "git" "init" "-q" :dir dir)
      (doseq [n names] (spit (io/file dir n) (str "content of " n)))
      (f dir)
      (finally
        (fs/delete-tree dir)))))

(defn ^{:stratum 0} release-interceptor []
  (phase/get-phase-interceptor {:phase :release}))

(defn ^{:stratum 0} release-ctx
  [worktree impl-status]
  {:execution/id            (random-uuid)
   :execution/input         {:description "Test release" :title "Add feature"}
   :execution/metrics       {:tokens 0 :duration-ms 0}
   :execution/phase-results {:implement {:result {:status impl-status}}}
   :worktree-path           worktree
   :phase-config            {:phase :release}})

(def ^{:stratum 0} index-lock-stderr
  "fatal: Unable to create '/workspace/.git/index.lock': File exists.")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} capsule-files-exec
  "Executor stub for a capsule scan: `git status` lists `files` ([[path
   content]]) as untracked, and each read answers `head-b64` of its file
   at the read's byte count, recorded in `asked`."
  [files asked]
  (fn [_executor _env-id command _opts]
    (if (str/starts-with? command "git status")
      {:ok? true :data {:exit-code 0 :stdout (apply str (map #(str "?? " (first %) "\u0000") files))}}
      (let [[_ path n] (re-find #"'/workspace/([^']*)' (\d+)$" command)]
        (swap! asked conj (parse-long n))
        {:ok? true :data {:exit-code 0 :stdout (head-b64 (get (into {} files) path) (parse-long n))}}))))

(defn ^{:stratum 1} enter-error
  "Run the release interceptor's :enter on `ctx` and return the thrown
   ExceptionInfo, or nil when enter returned normally."
  [ctx]
  (try
    ((:enter (release-interceptor)) ctx)
    nil
    (catch clojure.lang.ExceptionInfo e e)))

(deftest ^{:stratum 1} local-scan-reports-non-repo-dir-test
  (testing "git status in a directory that is not a repo returns a git-status-failed anomaly"
    (with-non-repo-dir
      (fn [dir]
        (let [result (scan-local dir)]
          (is (anomaly/anomaly? result) "a failed scan is not an empty file list")
          (is (= :unavailable (:anomaly/type result)))
          (is (= :release/git-status-failed (get-in result [:anomaly/data :type])))
          (is (pos? (get-in result [:anomaly/data :exit] 0)))
          (is (str/includes? (str (:anomaly/message result)) "not a git repository")
              "git's own error reaches the message"))))))

(deftest ^{:stratum 1} local-scan-reports-missing-directory-test
  (testing "a worktree path that does not exist returns an anomaly, not []"
    (let [missing (str (io/file (System/getProperty "java.io.tmpdir")
                                (str "release-scan-missing-" (random-uuid))))
          result  (scan-local missing)]
      (is (anomaly/anomaly? result))
      (is (= :release/git-status-failed (get-in result [:anomaly/data :type])))
      (is (= missing (get-in result [:anomaly/data :worktree-path]))))))

(deftest ^{:stratum 1} capsule-scan-reports-executor-error-test
  (testing "an executor error result ({:ok? false}) returns an anomaly carrying it"
    (let [exec-error {:code :exec-failed :message "container not running"}
          result     (scan-capsule (stub-execute-fn {"git status" {:ok? false :error exec-error}})
                                   "/workspace")]
      (is (anomaly/anomaly? result))
      (is (= :release/git-status-failed (get-in result [:anomaly/data :type])))
      (is (= exec-error (get-in result [:anomaly/data :executor/error])))
      (is (str/includes? (str (:anomaly/message result)) "container not running")))))

(deftest ^{:stratum 1} capsule-scan-reports-non-zero-exit-test
  (testing "git status exiting non-zero in the capsule (held index.lock) returns an anomaly"
    (let [result (scan-capsule (stub-execute-fn {"git status" {:ok? true
                                                               :data {:exit-code 128
                                                                      :stdout ""
                                                                      :stderr index-lock-stderr}}})
                               "/workspace")]
      (is (anomaly/anomaly? result))
      (is (= 128 (get-in result [:anomaly/data :exit])))
      (is (str/includes? (str (:anomaly/message result)) "index.lock")))))

(deftest ^{:stratum 1} capsule-scan-reports-failed-file-read-test
  (testing "a failed cat of a listed file returns an anomaly instead of empty content"
    (let [result (scan-capsule (stub-execute-fn {"git status" {:ok? true
                                                               :data {:exit-code 0
                                                                      :stdout "?? src/feature.clj\u0000"}}
                                                 "sh -c"      {:ok? true
                                                               :data {:exit-code 1
                                                                      :stdout ""
                                                                      :stderr "cat: src/feature.clj: Permission denied"}}})
                               "/workspace")]
      (is (anomaly/anomaly? result))
      (is (str/includes? (str (:anomaly/message result)) "Permission denied")))))

(deftest ^{:stratum 1} capsule-scan-reports-thrown-executor-test
  (testing "an executor that throws returns an anomaly with the exception message"
    (let [result (scan-capsule (fn [& _] (throw (ex-info "socket closed" {})))
                               "/workspace")]
      (is (anomaly/anomaly? result))
      (is (str/includes? (str (:anomaly/message result)) "socket closed")))))

(deftest ^{:stratum 1} capsule-scan-reads-listed-files-test
  (testing "a successful capsule scan still returns the listed files with content"
    (let [result (scan-capsule (stub-execute-fn {"git status" {:ok? true
                                                               :data {:exit-code 0
                                                                      :stdout "?? src/feature.clj\u0000 D src/old.clj\u0000"}}
                                                 "sh -c"      {:ok? true
                                                               :data {:exit-code 0
                                                                      :stdout (head-b64 "(ns feature)" 13)}}})
                               "/workspace")]
      (is (= [{:path "src/feature.clj" :content "(ns feature)" :action :create}
              {:path "src/old.clj" :content "" :action :delete}]
             result)))))

(deftest ^{:stratum 1} capsule-scan-reads-paths-shell-would-mangle-test
  (testing "paths with a space, $, ; or non-ASCII are read as named, through a real sh -c"
    (let [dir   (str (fs/create-temp-dir {:prefix "release-scan-names-"}))
          names ["my file.clj" "Foo$Bar.clj" "semi;colon.clj" "\u00e9.clj"]]
      (try
        (shell/sh "git" "init" "-q" :dir dir)
        (doseq [n names] (spit (io/file dir n) (str "content of " n)))
        (let [result (scan-capsule local-sh-execute-fn dir)]
          (is (not (anomaly/anomaly? result)) (str "scan failed: " (:anomaly/message result)))
          (is (= (set (map (fn [n] {:path n :content (str "content of " n) :action :create}) names))
                 (set result))))
        (finally
          (fs/delete-tree dir))))))

(deftest ^{:stratum 1} local-scan-reads-names-git-quotes-test
  (testing "a path with a space or non-ASCII characters is listed with its content"
    (with-repo-holding (conj names-git-quotes "plain.clj")
      (fn [dir]
        (is (= (set (map (fn [n] {:path n :content (str "content of " n) :action :create})
                         (conj names-git-quotes "plain.clj")))
               (set (scan-local dir))))))))

(deftest ^{:stratum 1} local-release-includes-names-git-quotes-test
  (testing "files whose names git quotes reach the release executor"
    (with-repo-holding names-git-quotes
      (fn [dir]
        (let [seen (atom nil)]
          (with-redefs [release-executor/prepare-release
                        (fn [workflow-state _exec-context _opts]
                          (reset! seen workflow-state)
                          {:success? true :artifacts [] :metrics {:files-written 0}})]
            ((:enter (release-interceptor)) (release-ctx dir :success)))
          (is (= (set names-git-quotes)
                 (->> (:workflow/artifacts @seen)
                      (mapcat (comp :code/files :artifact/content))
                      (map :path)
                      set))))))))

(deftest ^{:stratum 1} test-a-capsule-read-or-listing-that-cannot-be-trusted-fails-the-scan
  (testing "given git status stopped at the capture limit (exit 141, no output) → a failed scan, nothing read"
    (let [result (scan-capsule (stub-execute-fn {"git status" {:ok? true :output-limit? true
                                                               :data {:exit-code 141 :stdout ""
                                                                      :stderr "output past the limit"}}})
                               "/workspace")]
      (is (= [:release/git-status-failed 141] ((juxt :type :exit) (:anomaly/data result))))))
  (testing "given a read whose output is not base64 → a failed scan, not an empty file"
    (let [result (scan-capsule (stub-execute-fn {"git status" {:ok? true :data {:exit-code 0 :stdout "?? a.clj\u0000"}}
                                                 "sh -c"      {:ok? true :data {:exit-code 0 :stdout "YQ="}}})
                               "/workspace")]
      (is (= :release/git-status-failed (get-in result [:anomaly/data :type])))
      (is (str/includes? (:anomaly/message result) "did not return base64")))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} release-raises-git-failure-not-zero-files-test
  (testing "enter-release surfaces the git error instead of :release/zero-files"
    (with-non-repo-dir
      (fn [dir]
        (let [ex (enter-error (release-ctx dir :success))]
          (is (some? ex) "enter must fail when the scan cannot run")
          (is (= :release/git-status-failed (:type (ex-data ex))))
          (is (str/includes? (str (ex-message ex)) "not a git repository"))
          (testing "and the error handler retries it instead of failing terminally"
            (let [result ((:error (release-interceptor))
                          {:phase {:iterations 0 :budget {:iterations 2}}
                           :phase-config {:phase :release}
                           :execution/metrics {:tokens 0 :duration-ms 0}}
                          ex)]
              (is (phase/retrying? (:phase result))))))))))

(deftest ^{:stratum 2} release-does-not-skip-on-git-failure-test
  (testing "an :already-implemented release whose scan fails is not skipped as complete"
    (with-non-repo-dir
      (fn [dir]
        (let [ex (enter-error (release-ctx dir :already-implemented))]
          (is (some? ex) "a failed scan must not read as 'nothing to release'")
          (is (= :release/git-status-failed (:type (ex-data ex)))))))))

(deftest ^{:stratum 2} governed-release-raises-executor-error-test
  (testing "governed enter-release surfaces the capsule executor's error"
    (let [ctx (assoc (release-ctx "/workspace" :success)
                     :execution/mode        :governed
                     :execution/execute-fn  (stub-execute-fn
                                             {"git status" {:ok? false
                                                            :error {:code :exec-failed
                                                                    :message "container not running"}}})
                     :execution/executor     :mock-executor
                     :execution/environment-id "env-1")
          ex  (enter-error ctx)]
      (is (some? ex))
      (is (= :release/git-status-failed (:type (ex-data ex))))
      (is (str/includes? (str (ex-message ex)) "container not running")))))

(deftest ^{:stratum 2} failed-skip-probe-is-not-rescanned-into-zero-files-test
  (testing "an :already-implemented release whose skip probe fails raises the
            probe's error, even when a rescan would come back clean"
    (let [calls      (atom 0)
          execute-fn (fn [_executor _env-id command _opts]
                       (when (str/starts-with? command "git status")
                         (if (= 1 (swap! calls inc))
                           {:ok? true :data {:exit-code 128 :stdout "" :stderr index-lock-stderr}}
                           {:ok? true :data {:exit-code 0 :stdout ""}})))
          ctx        (assoc (release-ctx "/workspace" :already-implemented)
                            :execution/mode           :governed
                            :execution/execute-fn     execute-fn
                            :execution/executor       :mock-executor
                            :execution/environment-id "env-1")
          ex         (enter-error ctx)]
      (is (= :release/git-status-failed (:type (ex-data ex)))
          "the probe's own error, not a terminal :release/zero-files")
      (is (str/includes? (str (ex-message ex)) "index.lock"))
      (testing "and the retried attempt, now scanning clean, skips as before"
        (is (= :completed (get-in ((:enter (release-interceptor)) ctx)
                                  [:phase :status])))))))

(deftest ^{:stratum 2} test-a-capsule-scan-reads-within-the-capsule-limits
  (let [files  [["a.clj" "abcd"] ["b.clj" "abcd"] ["c.clj" "ab"]]
        limits #(assoc capsule-reads/reads :capsule/max-file-bytes %1 :capsule/max-total-bytes %2 :capsule/max-files %3)
        scan   (fn [lim files]
                 (let [asked (atom [])]
                   (with-redefs [capsule-reads/reads lim]
                     [(scan-capsule (capsule-files-exec files asked) "/workspace") @asked])))
        refusal (juxt :anomaly/type :anomaly/data)]
    (testing "given files within the limits → read whole; each read asks for what is left, and a byte more"
      (let [[result asked] (scan (limits 4 10 3) files)]
        (is (= ["abcd" "abcd" "ab"] (mapv :content result)))
        (is (= [5 5 3] asked))))
    (testing "given a file past the file cap → refused, naming it and the file cap; the files after it unread"
      (let [[result asked] (scan (limits 3 100 3) files)]
        (is (= [:exhausted {:limit :capsule/max-file-bytes :paths ["a.clj"] :max-bytes 3}] (refusal result)))
        (is (= [4] asked))))
    (testing "given files past the total → refused at the file that passes it, naming the total"
      (let [[result asked] (scan (limits 4 6 3) files)]
        (is (= [:exhausted {:limit :capsule/max-total-bytes :paths ["b.clj"] :max-bytes 6}] (refusal result)))
        (is (= [5 3] asked))))
    (testing "given more files than :capsule/max-files → refused before any read"
      (let [[result asked] (scan (limits 4 100 2) files)]
        (is (= [:exhausted {:limit :capsule/max-files :max-files 2 :file-count 3}] (refusal result)))
        (is (empty? asked))))
    (testing "given bytes that are not UTF-8 → each counted at its length, not its decoded text's"
      (let [ff (byte-array 3 (byte -1))]
        (is (= ["\ufffd\ufffd\ufffd" "\ufffd\ufffd\ufffd"]
               (mapv :content (first (scan (limits 4 6 3) [["x.bin" ff] ["y.bin" ff]])))))))
    (testing "given a read cut inside a character by what is left of the total → refused past the total"
      (is (= :capsule/max-total-bytes
             (get-in (first (scan (limits 6 6 3) [["a.clj" "ab"] ["w.clj" "\u00e9\u00e9\u00e9"]]))
                     [:anomaly/data :limit]))))))
