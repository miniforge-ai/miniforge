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
(ns ai.miniforge.release-executor.interrupt-integration-test
  "An interrupt on the release path: shell/run-bounded interrupted while
   it waits kills the process it started and that process's descendants,
   releases the output readers, and returns the interrupt as data with the
   thread's interrupt flag set; remote-branch-sha! interrupted fails and
   keeps the flag set. Project tests: they wait for real processes to
   start and end, and build a repository."
  (:require
   [ai.miniforge.git-repo-fixtures :refer [git!]]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.shell :as shell]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} handle-from
  "The process whose pid the file at `path` holds once a process writes
   it, waiting up to `ms`; nil when none appears."
  ^java.lang.ProcessHandle [path ms]
  (loop [left ms]
    (let [pid (when (fs/exists? path) (parse-long (str/trim (slurp path))))]
      (cond
        pid         (.orElse (java.lang.ProcessHandle/of (long pid)) nil)
        (neg? left) nil
        :else       (do (Thread/sleep 20) (recur (- left 20)))))))

(defn- ^{:stratum 0} appears-within?
  "True once a file exists at `path`, waiting up to `ms`."
  [path ms]
  (loop [left ms]
    (cond
      (fs/exists? path) true
      (neg? left)       false
      :else             (do (Thread/sleep 20) (recur (- left 20))))))

(defn- ^{:stratum 0} parent-pid
  "The pid of `handle`'s parent process, or nil."
  [^java.lang.ProcessHandle handle]
  (some-> handle .parent (.orElse nil) .pid))

(defn- ^{:stratum 0} gone-within?
  "True once `handle`'s process has exited, waiting up to `ms`."
  [^java.lang.ProcessHandle handle ms]
  (loop [left ms]
    (cond
      (not (.isAlive handle)) true
      (neg? left)             false
      :else                   (do (Thread/sleep 50) (recur (- left 50))))))

(deftest ^{:stratum 0} remote-branch-sha-keeps-an-interrupt-test
  (testing "an interrupt during a get-url call or the ls-remote fails the lookup and leaves the thread's interrupt flag set:
            the check's read of the push URLs as a refusal, the ls-remote with its message"
    (let [base     (fs/create-temp-dir {:prefix "release-remote-interrupt-"})
          worktree (str (fs/path base "worktree"))
          run      shell/run-bounded]
      (try
        (fs/create-dirs worktree)
        (git! worktree "init" "-q")
        (git! worktree "remote" "add" "origin" (str (fs/path base "remote.git")))
        (doseq [step ["get-url" "ls-remote"]]
          (with-redefs [shell/run-bounded (fn [args opts]
                                            (if (some #{step} args)
                                              (do (.interrupt (Thread/currentThread))
                                                  {:exit shell/interrupted-exit-code :out "" :err "fake interrupt"
                                                   :interrupted? true})
                                              (run args opts)))]
            ;; Read the flag before any assertion: `is` clears a pending interrupt.
            (let [r     (git/remote-branch-sha! worktree "fix/x" nil)
                  flag? (Thread/interrupted)]
              (is (not (:success? r)) step)
              (is (true? (:interrupted? r)) step)
              (if (= "get-url" step)
                (is (= :origin-config-unread (:refusal r)) step)
                (is (str/includes? (str (:error r)) "fake interrupt") step))
              (is flag? step))))
        (finally
          (Thread/interrupted)
          (fs/delete-tree base))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} an-interrupt-kills-the-command-and-its-children-test
  (testing "an interrupt while run-bounded waits kills the shell it started and the sleep that shell started, then returns the interrupt as data naming the command, the flag set"
    (let [dir       (fs/create-temp-dir {:prefix "shell-interrupt-"})
          shell-pid (str (fs/path dir "shell.pid"))
          sleep-pid (str (fs/path dir "sleep.pid"))
          script    (str "echo $$ > '" shell-pid "'; sleep 30 & echo $! > '" sleep-pid "'; wait")
          outcome   (promise)
          runner    (Thread. ^Runnable
                     (fn []
                       (let [r (shell/run-bounded ["sh" "-c" script] {:timeout-ms 60000})]
                         ;; Read before anything else can clear it.
                         (deliver outcome {:r r :flag? (.isInterrupted (Thread/currentThread))}))))]
      (try
        (.start runner)
        (let [sh    (handle-from shell-pid 5000)
              sleep (handle-from sleep-pid 5000)
              ;; Before anything is killed: the pids are this test's sh,
              ;; started by this process, and the sleep that sh started.
              ours? (and sh sleep
                         (= (.pid (java.lang.ProcessHandle/current)) (parent-pid sh))
                         (= (.pid sh) (parent-pid sleep)))]
          (is ours? "the pids read are the sh this test started and its sleep")
          (when ours? (.interrupt runner))
          (let [{:keys [r flag?]} (deref outcome 10000 nil)]
            (is (:interrupted? r))
            (is (= shell/interrupted-exit-code (:exit r)))
            (is (str/starts-with? (str (:err r)) "sh -c "))
            (is (str/includes? (str (:err r)) "was interrupted"))
            (is (true? flag?))
            (is (and sh (gone-within? sh 3000)) "the shell is killed")
            (is (and sleep (gone-within? sleep 3000)) "the sleep it started is killed")))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 1} an-interrupt-releases-the-readers-after-the-kill-test
  (testing "the interrupt branch releases the output readers after the kill and before it returns, with the flag set; the kill is stubbed, so nothing is signalled and the sh ends by itself"
    (let [dir     (fs/create-temp-dir {:prefix "shell-interrupt-readers-"})
          started (str (fs/path dir "started"))
          steps   (atom [])
          outcome (promise)
          runner  (Thread. ^Runnable
                   (fn []
                     (let [r (with-redefs-fn {#'shell/destroy-all!     (fn [& _] (swap! steps conj :kill))
                                              #'shell/release-readers! (fn [& _] (swap! steps conj :readers) true)}
                               #(shell/run-bounded ["sh" "-c" (str "echo > '" started "'; sleep 2")]
                                                   {:timeout-ms 60000}))]
                       ;; Read before anything else can clear it.
                       (deliver outcome {:r r :flag? (.isInterrupted (Thread/currentThread))}))))]
      (try
        (.start runner)
        (is (appears-within? started 5000) "the sh started")
        (.interrupt runner)
        (let [{:keys [r flag?]} (deref outcome 10000 nil)]
          (is (:interrupted? r))
          (is (str/includes? (str (:err r)) "child processes were killed"))
          (is (true? flag?) "the flag is set again after the wait's catch cleared it")
          (is (= [:kill :readers] @steps)))
        (.join runner 5000)
        (finally (fs/delete-tree dir))))))
