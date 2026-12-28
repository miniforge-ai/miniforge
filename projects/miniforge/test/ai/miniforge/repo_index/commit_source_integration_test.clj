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
  "The commit source's batch with real git: it reads a blob larger than a
   pipe buffer whole, gives nothing for a blob git cannot give, and ends
   its process and watcher on every exit."
  (:require
   [ai.miniforge.git-env.interface :as git-env]
   [ai.miniforge.repo-index.blob-content :as blob-content]
   [ai.miniforge.repo-index.scanner-git :as scanner-git]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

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
      [(try (f) (catch clojure.lang.ExceptionInfo e {:thrown e})) @procs])))

(defn- ^{:stratum 0} fake-batch
  "A start-batch that runs SCRIPT under `sh -c` in place of git."
  [script]
  (fn [_repo-root] (.start (ProcessBuilder. ^java.util.List ["sh" "-c" script]))))

;------------------------------------------------------------------------------ Layer 1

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

;------------------------------------------------------------------------------ Layer 2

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
            (is (not-any? watcher-alive? procs))))))))

(deftest ^{:stratum 2} test-each-early-exit-ends-the-batch
  (with-repo
    (fn [{:keys [repo blob-a]}]
      (testing "given a blob whose bytes are not followed by a line feed → nil, and the process is gone"
        (let [[result procs] (with-batches (fake-batch "read id; printf '%s blob 3\\nabcX' \"$id\"; exec sleep 30")
                               #(scanner-git/read-blobs! repo [blob-a] blob-content/line-count))]
          (is (nil? result))
          (is (not-any? #(.isAlive ^Process %) procs))
          (is (not-any? watcher-alive? procs))))
      (testing "given a git that does not start → nil"
        (is (= [nil []] (with-batches (fn [_] (throw (java.io.IOException. "no git")))
                          #(scanner-git/read-blobs! repo [blob-a] blob-content/line-count)))))
      (testing "given a reducing function that throws → the throw, and the process is gone"
        (let [boom (fn ([] 0) ([acc] acc) ([_ _ _] (throw (ex-info "boom" {}))))
              [result procs] (with-batches scanner-git/start-batch #(scanner-git/read-blobs! repo [blob-a] boom))]
          (is (= "boom" (ex-message (:thrown result))))
          (is (not-any? #(.isAlive ^Process %) procs))
          (is (not-any? watcher-alive? procs))))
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
