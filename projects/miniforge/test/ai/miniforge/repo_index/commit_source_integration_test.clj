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
(ns ai.miniforge.repo-index.commit-source-integration-test
  "The commit source with real git: it reads the commit's blobs and
   nothing on disk, for the index and its search index, gives no index for
   a blob git cannot give and fetches none, and ends its batch on every
   exit. The default index keeps the values the scanner gave before."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.git-env.interface :as git-env]
   [ai.miniforge.repo-index.blob-content :as blob-content]
   [ai.miniforge.repo-index.interface :as repo-index]
   [ai.miniforge.repo-index.scanner-git :as scanner-git]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git!
  "git with ARGS in DIR, hooks off and unsigned, from this process's
   environment without `git-env/repository-env-vars` and with EXTRA-ENV.
   Its trimmed output; throws when git fails."
  [dir extra-env & args]
  (let [{:keys [exit out err]} (apply shell/sh "git" "-c" "core.hooksPath=/dev/null"
                                      "-c" "user.name=t" "-c" "user.email=t@example.invalid"
                                      "-c" "commit.gpgsign=false" "-c" "init.defaultBranch=main"
                                      (concat args [:dir (str dir)
                                                    :env (merge (git-env/without-repository-env (System/getenv))
                                                                extra-env)]))]
    (when-not (zero? exit) (throw (ex-info err {:args args})))
    (str/trim out)))

(defn- ^{:stratum 0} lines-by-path
  "Each file INDEX lists, with its line count."
  [index]
  (into {} (map (juxt :path :lines)) (:files index)))

(defn- ^{:stratum 0} watcher-alive?
  "True when PROC's `scanner-git/watch!` thread still runs."
  [^Process proc]
  (boolean (some #(and (.isAlive ^Thread %) (= (str "repo-index-cat-file-watch-" (.pid proc)) (.getName ^Thread %)))
                 (keys (Thread/getAllStackTraces)))))

(defn- ^{:stratum 0} with-batches
  "Call F with `scanner-git/start-batch` replaced by START, recording each
   process it starts. [F's result or {:thrown e}, the processes]."
  [start f]
  (let [procs (atom [])]
    (with-redefs [scanner-git/start-batch (fn [repo-root] (let [p (start repo-root)] (swap! procs conj p) p))]
      [(try+ (f) (catch map? _ {:thrown (:throwable &throw-context)})) @procs])))

(defn- ^{:stratum 0} fake-batch
  "A start-batch that runs SCRIPT under `sh -c` in place of git."
  [script]
  (fn [_repo-root] (.start (ProcessBuilder. ^java.util.List ["sh" "-c" script]))))

(defn- ^{:stratum 0} spin-until
  "Spin until PRED holds, at most 5 s: true when it held."
  [pred]
  (let [deadline (+ (System/nanoTime) 5000000000)]
    (loop []
      (cond (pred) true
            (> (System/nanoTime) deadline) false
            :else (do (Thread/onSpinWait) (recur))))))

(defn- ^{:stratum 0} git-at-least?
  "True when the git on PATH is MAJOR.MINOR or later."
  [major minor]
  (let [[_ a b] (re-find #"(\d+)\.(\d+)" (:out (shell/sh "git" "--version")))]
    (>= (compare [(parse-long a) (parse-long b)] [major minor]) 0)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} interrupting-watch
  "A `scanner-git/watch!` that interrupts READER once DONE holds and READER
   waits in the reap, and ends once that interrupt has woken it."
  ^Thread [_proc ^Thread reader done]
  (doto (Thread. ^Runnable (fn interrupt-reap []
                             (when (spin-until #(and @done (= java.lang.Thread$State/TIMED_WAITING (.getState reader))))
                               (.interrupt reader)
                               (spin-until #(not (.isInterrupted reader))))))
    (.setDaemon true)
    (.start)))

(defn- ^{:stratum 1} with-repo
  "Call F with {:repo :blob-a} for a repository with no template whose one
   commit holds src/a.clj (2 lines), src/b.clj (1), docs/c.md (3: a line
   feed, a carriage return and both), link.clj, a link to src/a.clj, and
   sub, a submodule entry. After the commit src/a.clj is edited to 5
   lines on disk and src/b.clj deleted. Deleted after."
  [f]
  (let [base (fs/create-temp-dir {:prefix "commit-source-"})]
    (try
      (let [repo (str (fs/path base "repo"))]
        (fs/create-dirs (fs/path repo "src"))
        (fs/create-dirs (fs/path repo "docs"))
        (git! repo {} "init" "-q" "--template=")
        (spit (str (fs/path repo "src/a.clj")) "(ns a)\n(def x 1)\n")
        (spit (str (fs/path repo "src/b.clj")) "(ns b)\n")
        (spit (str (fs/path repo "docs/c.md")) "c\r\nd\re\n")
        (fs/create-sym-link (fs/path repo "link.clj") (fs/path "src/a.clj"))
        (git! repo {} "add" ".")
        (git! repo {} "commit" "-q" "-m" "files")
        (git! repo {} "update-index" "--add" "--cacheinfo" (str "160000," (git! repo {} "rev-parse" "HEAD") ",sub"))
        (git! repo {} "commit" "-q" "-m" "sub")
        (spit (str (fs/path repo "src/a.clj")) "(ns a)\n1\n2\n3\n4\n")
        (fs/delete (fs/path repo "src/b.clj"))
        (f {:repo repo :blob-a (git! repo {} "rev-parse" "HEAD:src/a.clj")}))
      (finally
        (fs/delete-tree base)))))

(deftest ^{:stratum 1} test-the-commit-source-fetches-nothing-a-partial-clone-lacks
  (if-not (git-at-least? 2 45)
    (println "skipped: GIT_NO_LAZY_FETCH needs git 2.45 or later")
    (let [base (fs/create-temp-dir {:prefix "commit-source-promisor-"})]
      (try
        (let [src (str (fs/path base "src"))
              dst (str (fs/path base "dst"))]
          (fs/create-dirs src)
          (git! src {} "init" "-q" "--template=")
          (spit (str (fs/path src "a.clj")) "(ns a)\n")
          (git! src {} "add" "a.clj")
          (git! src {} "commit" "-q" "-m" "a")
          (git! src {} "config" "uploadpack.allowFilter" "true")
          (git! base {} "clone" "-q" "--no-local" "--filter=blob:none" "--no-checkout" "--template="
                (str "file://" src) dst)
          (let [blob    (git! src {} "rev-parse" "HEAD:a.clj")
                absent? #(not (zero? (:exit (shell/sh "git" "cat-file" "-e" blob :dir dst
                                                      :env (merge (git-env/without-repository-env (System/getenv))
                                                                  {"GIT_NO_LAZY_FETCH" "1"})))))]
            (testing "given a blob-less partial clone → no index, no batch read, and the blob still absent"
              (is (absent?))
              (is (nil? (repo-index/build-index dst {:source :commit})))
              (is (nil? (scanner-git/read-blobs! dst [blob] blob-content/line-count)))
              (is (absent?)))))
        (finally
          (fs/delete-tree base))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-default-index-gives-what-the-scanner-gave-before
  (with-repo
    (fn [{:keys [repo]}]
      (testing "given an edited and a deleted file, a link and a submodule → the disk's counts, the link skipped
                and no submodule, as the scanner gave before the commit source"
        (let [index (repo-index/build-index repo)]
          (is (nil? (:source index)))
          (is (= {"src/a.clj" 5 "src/b.clj" 0 "docs/c.md" 3} (lines-by-path index)))
          (is (= [{:path "link.clj" :reason :symlink}] (:files-skipped index)))
          (is (= "(ns a)\n1\n2\n3\n4" (:content (repo-index/get-file index "src/a.clj"))))
          (is (nil? (repo-index/get-file index "src/b.clj"))))))))

(deftest ^{:stratum 2} test-a-commit-index-reads-the-commit-s-blobs-and-nothing-on-disk
  (with-repo
    (fn [{:keys [repo]}]
      (let [index (repo-index/build-index repo {:source :commit})]
        (testing "given the same repository → the commit's counts, the link and the submodule skipped"
          (is (= :commit (:source index)))
          (is (= {"src/a.clj" 2 "src/b.clj" 1 "docs/c.md" 3} (lines-by-path index)))
          (is (= #{{:path "link.clj" :reason :symlink} {:path "sub" :reason :submodule}} (set (:files-skipped index))))
          (is (= {:path "src/a.clj" :content "(ns a)\n(def x 1)" :lines 2 :truncated? false}
                 (repo-index/get-file index "src/a.clj")))
          (is (= "(ns b)" (:content (repo-index/get-file index "src/b.clj")))))
        (testing "given every working-tree file deleted → the same index and the same file"
          (doseq [path ["src" "docs" "link.clj"]] (fs/delete-tree (fs/path repo path)))
          (let [again (repo-index/build-index repo {:source :commit})]
            (is (= (dissoc index :indexed-at) (dissoc again :indexed-at)))
            (is (= "(ns b)" (:content (repo-index/get-file again "src/b.clj"))))))))))

(deftest ^{:stratum 2} test-a-commit-index-s-search-reads-the-commit-s-blobs
  (with-repo
    (fn [{:keys [repo]}]
      (let [index  (repo-index/build-index repo {:source :commit})
            search (repo-index/build-search-index index)
            found  (fn [search-index query] (set (map :path (repo-index/search-lex search-index query))))]
        (testing "given src/a.clj edited and src/b.clj deleted on disk → the commit's text of each is searched"
          (is (= #{"src/a.clj"} (found search "def")))
          (is (= #{"src/b.clj"} (found search "b"))))
        (testing "given the same repository read from disk → neither"
          (let [disk (repo-index/build-search-index (repo-index/build-index repo))]
            (is (empty? (found disk "def")))
            (is (empty? (found disk "b")))))
        (testing "given every working-tree file deleted → the same search index"
          (doseq [path ["src" "docs" "link.clj"]] (fs/delete-tree (fs/path repo path)))
          (is (= search (repo-index/build-search-index (repo-index/build-index repo {:source :commit})))))
        (testing "given a record whose blob the repository lacks → the unavailable anomaly"
          (let [ghost (assoc (first (:files index)) :path "ghost.clj" :blob-sha (apply str (repeat 40 "1")) :generated? false)
                result (repo-index/build-search-index (update index :files conj ghost))]
            (is (= :unavailable (:anomaly/type result)))
            (is (= :anomalies.repo-index/search-commit-unreadable (anomaly/subtype result)))))))))

(deftest ^{:stratum 2} test-a-clean-tree-s-search-index-is-the-same-from-both-sources
  (with-repo
    (fn [{:keys [repo]}]
      (fs/create-dirs (fs/path repo "out"))
      (spit (str (fs/path repo "out/gen.js")) "generated only\n")
      (fs/write-bytes (fs/path repo "bin.dat") (byte-array (map unchecked-byte [0 0xFF 0xC3 0x61 0x0A])))
      (git! repo {} "add" "-f" "out/gen.js" "bin.dat")
      (git! repo {} "commit" "-q" "-m" "generated and binary")
      (git! repo {} "checkout" "--" "src")
      (testing "given a clean tree with a generated file, a binary file, a CR and a CRLF → the same search index
                from disk and from the commit, without the generated file"
        (let [commit (repo-index/build-search-index (repo-index/build-index repo {:source :commit}))]
          (is (= (repo-index/build-search-index (repo-index/build-index repo)) commit))
          (is (= #{"src/a.clj" "src/b.clj" "docs/c.md" "bin.dat"} (set (keys (:docs commit))))))))))

(deftest ^{:stratum 2} test-a-blob-larger-than-a-pipe-buffer-reads-whole
  (with-repo
    (fn [{:keys [repo]}]
      (let [text (apply str (repeat 20000 "0123456789012345678901234567890123456789012345678\n"))
            _    (spit (str (fs/path repo "big.txt")) text)
            id   (git! repo {} "hash-object" "-w" "big.txt")]
        (testing "given a 1 MB blob, asked for and read on one thread → its whole text and line count"
          (is (= [{:content (subs text 0 (dec (count text))) :lines 20000 :truncated? false}]
                 (scanner-git/read-blobs! repo [id] (blob-content/first-lines 20000))))
          (is (= [20000 20000] (scanner-git/read-blobs! repo [id id] blob-content/line-count))))))))

(deftest ^{:stratum 2} test-a-blob-reduced-early-is-read-to-its-end-before-the-next
  (with-repo
    (fn [{:keys [repo]}]
      (let [line "0123456789012345678901234567890123456789012345678"]
        (spit (str (fs/path repo "big.txt")) (apply str (repeat 20000 (str line "\n"))))
        (spit (str (fs/path repo "small.txt")) "x\ny\n")
        (testing "given a 1 MB blob capped at its first line, then another blob → both reads are right"
          (is (= [{:content line :lines 1 :truncated? true} {:content "x" :lines 1 :truncated? true}]
                 (scanner-git/read-blobs! repo (mapv #(git! repo {} "hash-object" "-w" %) ["big.txt" "small.txt"])
                                          (blob-content/first-lines 1)))))))))

(deftest ^{:stratum 2} test-a-blob-git-cannot-give-gives-nothing-and-leaves-no-process
  (with-repo
    (fn [{:keys [repo blob-a]}]
      (let [missing (apply str (repeat 40 "1"))]
        (testing "given a missing id between two present ones → nil, and the batch and its watcher are gone"
          (let [[result procs] (with-batches scanner-git/start-batch
                                 #(scanner-git/read-blobs! repo [blob-a missing blob-a] blob-content/line-count))]
            (is (nil? result))
            (is (= 1 (count procs)))
            (is (not-any? #(.isAlive ^Process %) procs))
            (is (not-any? watcher-alive? procs))))
        (testing "given a tree whose blob the repository lacks → no index"
          (git! repo {} "update-index" "--add" "--cacheinfo" (str "100644," missing ",ghost.clj"))
          (let [tree (git! repo {} "write-tree" "--missing-ok")]
            (git! repo {} "update-ref" "HEAD" (git! repo {} "commit-tree" tree "-p" "HEAD" "-m" "ghost")))
          (is (nil? (repo-index/build-index repo {:source :commit}))))))))

(deftest ^{:stratum 2} test-each-early-exit-ends-the-batch
  (with-repo
    (fn [{:keys [repo blob-a]}]
      (testing "given a blob not followed by a line feed, or shorter than its size → nil, and the process is gone"
        (doseq [script ["read id; printf '%s blob 3\\nabcX' \"$id\"; exec sleep 30"
                        "read id; printf '%s blob 9\\nabc' \"$id\""]]
          (let [[result procs] (with-batches (fake-batch script)
                                 #(scanner-git/read-blobs! repo [blob-a] blob-content/line-count))]
            (is (nil? result))
            (is (not-any? #(.isAlive ^Process %) procs))
            (is (not-any? watcher-alive? procs)))))
      (testing "given a git that does not start → nil"
        (is (= [nil []] (with-batches (fn [_] (throw (java.io.IOException. "no git")))
                          #(scanner-git/read-blobs! repo [blob-a] blob-content/line-count)))))
      (testing "given a reducing function that throws → the throw, and the process is gone"
        (let [boom (fn ([] 0) ([acc] acc) ([_ _ _] (throw (ex-info "boom" {}))))
              [result procs] (with-batches scanner-git/start-batch #(scanner-git/read-blobs! repo [blob-a] boom))]
          (is (= "boom" (ex-message (:thrown result))))
          (is (not-any? #(.isAlive ^Process %) procs))
          (is (not-any? watcher-alive? procs))))
      (testing "given a reducing function that throws an IOException → nil, as for a pipe that fails, and the process
                is gone"
        (let [broken (fn ([] 0) ([acc] acc) ([_ _ _] (throw (java.io.IOException. "broken"))))
              [result procs] (with-batches scanner-git/start-batch #(scanner-git/read-blobs! repo [blob-a] broken))]
          (is (nil? result))
          (is (= 1 (count procs)))
          (is (not-any? #(.isAlive ^Process %) procs))
          (is (not-any? watcher-alive? procs))))
      (testing "given a reducing function whose completion sets the interrupt flag → nil, the flag still set, and
                the process gone; with no interrupt, the same id gives its count"
        (let [flagging (fn ([] (blob-content/line-count))
                         ([acc] (.interrupt (Thread/currentThread)) (blob-content/line-count acc))
                         ([acc buf n] (blob-content/line-count acc buf n)))
              [[result flag?] procs] (with-batches scanner-git/start-batch
                                       #(vector (scanner-git/read-blobs! repo [blob-a] flagging) (Thread/interrupted)))]
          (is (= [nil true] [result flag?]))
          (is (not-any? #(.isAlive ^Process %) procs))
          (is (not-any? watcher-alive? procs))
          (is (= [2] (scanner-git/read-blobs! repo [blob-a] blob-content/line-count)))))
      (testing "given a batch that answers nothing and an interrupt → nil soon, the flag still set, the process gone"
        (let [read   #(vector (scanner-git/read-blobs! repo [blob-a] blob-content/line-count)
                              (.isInterrupted (Thread/currentThread)))
              [result procs] (with-batches (fake-batch "exec sleep 30")
                               #(let [out (promise) t (Thread. ^Runnable (fn [] (deliver out (read))))]
                                  (.start t) (Thread/sleep 300) (.interrupt t)
                                  (deref out 5000 :hung)))]
          (is (= [nil true] result))
          (is (not-any? #(.isAlive ^Process %) procs))
          (is (not-any? watcher-alive? procs)))))))

(deftest ^{:stratum 2} test-an-interrupt-during-the-reap-is-kept
  (with-repo
    (fn [{:keys [repo blob-a]}]
      (with-redefs-fn {#'scanner-git/watch! interrupting-watch}
        (fn []
          (testing "given an interrupt while the reap waits after a missing id → nil, the flag set again, no throw"
            (let [[[result flag?] procs] (with-batches scanner-git/start-batch
                                           #(vector (scanner-git/read-blobs! repo [(apply str (repeat 40 "1"))]
                                                                             blob-content/line-count)
                                                    (Thread/interrupted)))]
              (is (= [nil true] [result flag?]))
              (is (not-any? #(.isAlive ^Process %) procs))))
          (testing "given the same interrupt after a reducing function throws → its throw, and the flag set again"
            (let [boom       (fn ([] 0) ([acc] acc) ([_ _ _] (throw (ex-info "boom" {}))))
                  [result _] (with-batches scanner-git/start-batch #(scanner-git/read-blobs! repo [blob-a] boom))
                  flag?      (Thread/interrupted)]
              (is (= ["boom" true] [(ex-message (:thrown result)) flag?])))))))))
