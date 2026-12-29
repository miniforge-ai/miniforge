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
(ns ai.miniforge.gate.git-fixtures
  "Temporary git repositories, and governed-run contexts over them, for the
   gate tests that read a checkout."
  (:require [ai.miniforge.gate.temp-dirs :as temp-dirs]
            [ai.miniforge.gate.timeouts-config :as timeouts-config]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str])
  (:import (java.nio.file Files Paths)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} temp-git-repo
  "A git repo with FILES ({path content}) committed at HEAD, in a fresh
   directory under the gate tests' run root (`temp-dirs/temp-dir!`).
   Returns the directory as a string."
  [files]
  (let [dir (temp-dirs/temp-dir! "mf-gate-test")]
    (shell/sh "git" "-C" dir "init" "-q")
    (shell/sh "git" "-C" dir "config" "user.email" "test@test")
    (shell/sh "git" "-C" dir "config" "user.name" "test")
    ;; A signing agent that is locked or absent fails the fixture commit,
    ;; and a gate then reads an empty HEAD and passes vacuously.
    (shell/sh "git" "-C" dir "config" "commit.gpgsign" "false")
    (doseq [[path content] files]
      (let [f (java.io.File. ^String dir ^String path)]
        (.mkdirs (.getParentFile f))
        (spit f content)))
    (shell/sh "git" "-C" dir "add" "-A")
    (shell/sh "git" "-C" dir "commit" "-q" "-m" "base")
    dir))

(def ^{:stratum 0} fifo-read-deadline-ms
  "How long a read near a FIFO may take before a test counts it as blocked:
   a reader that leaves the FIFO alone returns at once, while one that
   opens it waits for a writer that never comes."
  5000)

(defn ^{:stratum 0} fifo-link!
  "A FIFO named pipe in DIR, and LINK, a path under DIR, linking to it.
   Returns the FIFO's path."
  [dir link]
  (let [fifo (str dir "/pipe")]
    (shell/sh "mkfifo" fifo)
    (Files/createSymbolicLink (.toPath (java.io.File. ^String dir ^String link)) (.toPath (java.io.File. fifo))
                              (make-array FileAttribute 0))
    fifo))

(def ^{:stratum 0} thread-deadline-ms
  "How long `on-thread` waits for its call before counting it as hung."
  10000)

(defn ^{:stratum 0} head-of
  "The commit DIR's HEAD names."
  [dir]
  (str/trim (:out (shell/sh "git" "-C" dir "rev-parse" "HEAD"))))

(defn ^{:stratum 0} persist-attempt!
  "Write `files` ({path content}) into `dir` and commit them, as the
   implement phase's boundary persistence commits an attempt's work."
  [dir files]
  (doseq [[path content] files]
    (spit (str dir "/" path) content))
  (shell/sh "git" "-C" dir "add" "-A")
  (shell/sh "git" "-C" dir "commit" "-q" "-m" "implement phase completed"))

(defn ^{:stratum 0} relative-to-cwd
  "DIR as a path relative to the process directory."
  [dir]
  (let [no-parts (make-array String 0)]
    (str (.relativize (.toAbsolutePath (Paths/get "" no-parts)) (Paths/get dir no-parts)))))

(def ^{:stratum 0} host-ctx
  "A local-run context: a worktree path, no executor."
  {:execution/worktree-path "/w"})

(defn ^{:stratum 0} exited
  "`subprocess/run-bounded`'s result for a command that exited EXIT
   printing OUT."
  [exit out]
  {:outcome :exited :exit exit :out out :err ""})

(defn ^{:stratum 0} ended
  "`subprocess/run-bounded`'s result for a call that ended with OUTCOME
   (:timed-out, :overflowed or :interrupted) having read nothing."
  [outcome]
  {:outcome outcome :out "" :err ""})

(defn ^{:stratum 0} deadlines
  "The gates' deadlines as shipped (`timeouts-config/timeouts`), with
   OVERRIDES, timeouts.edn keys and values, in their place: a stand-in for
   that var."
  [overrides]
  (merge timeouts-config/timeouts overrides))

(defn ^{:stratum 0} capsule-ctx
  "A governed-run context: the host path does not exist, and the fake
   execute-fn runs a command in DIR only when given the capsule's own
   workdir (/workspace), as a real capsule checkout would."
  [dir]
  {:execution/worktree-path   "/host/path/not-in-the-capsule"
   :execution/capsule-workdir "/workspace"
   :execution/executor        ::capsule
   :execution/environment-id  "env-1"
   :execution/execute-fn      (fn [_executor _env-id cmd opts]
                                (if (= "/workspace" (:workdir opts))
                                  (let [r (shell/sh "sh" "-c" cmd :dir dir)]
                                    {:ok? true :data {:exit-code (:exit r) :stdout (:out r) :stderr (:err r)}})
                                  {:ok? true :data {:exit-code 128 :stdout ""}}))})

(def ^{:stratum 0} outside-text
  "What a file outside every checkout holds, which no gate may change."
  "outside\n")

(def ^{:stratum 0} old-text
  "What src/old.clj holds at `attempt`'s base commit, which the attempt
   leaves unchanged."
  "(ns old)\n")

(def ^{:stratum 0} linked-paths
  "The symbolic links `linked-attempt` adds, sorted."
  ["src/alias.clj" "src/outside.clj"])

(def ^{:stratum 0} hard-linked-path
  "The hard-linked file `linked-attempt` adds."
  "src/hard.clj")

(defn ^{:stratum 0} contents
  "The text of PATH in the worktree DIR."
  [dir path]
  (slurp (io/file dir path)))

(defn ^{:stratum 0} worktree-ctx
  "A local-run context over the worktree DIR."
  [dir]
  {:execution/worktree-path dir})

(defn ^{:stratum 0} link!
  "LINK, a path under DIR, made a symbolic link to TARGET."
  [dir link target]
  (Files/createSymbolicLink (.toPath (io/file dir link)) (.toPath (io/file target))
                            (make-array FileAttribute 0)))

(def ^{:stratum 0} outside-prefix
  "The name of each temporary file or directory outside every checkout
   starts with this, so a leftover one says which tests made it."
  "mf-gate-outside")

(defn ^{:stratum 0} failing-find-env
  "This process's environment with a `find` that always fails first on
   PATH: as :execution/git-env, the gate's checks on the host run with it."
  []
  (let [bin  (temp-dirs/temp-dir! "mf-gate-bin")
        find (io/file bin "find")]
    (spit find "#!/bin/sh\nexit 1\n")
    (.setExecutable find true)
    (assoc (into {} (System/getenv)) "PATH" (str bin ":" (System/getenv "PATH")))))

(def ^{:stratum 0} undecodable-names?
  "True where the file system takes a name that is not UTF-8, as Linux's
   do. macOS refuses one, so `undecodable-attempt` makes no such file
   there. The tests that use it run their rows of such a file only where
   this holds, and elsewhere assert only that the unchanged
   src/<U+FFFD>.clj is not rewritten."
  (= "Linux" (System/getProperty "os.name")))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} git-failed
  "`subprocess/run-bounded`'s result for a git that ran and exited 128, as
   one outside a repository does."
  (exited 128 ""))

(defn ^{:stratum 1} at-top
  "STUB, a stand-in for `subprocess/run-bounded`, except that the read of
   the checkout's prefix in its repository exits 0 printing nothing: the
   checkout is its repository's top."
  [stub]
  (fn [argv opts]
    (if (some #{"--show-prefix"} argv)
      (exited 0 "")
      (stub argv opts))))

(defn ^{:stratum 1} on-thread
  "[result flag] of (f) on another thread, its interrupt flag set first
   when `interrupted?`; flag is whether the flag was set when f returned.
   The flag is cleared afterwards, also when f throws, so the pooled
   thread does not keep it. [::hung false] when f has not returned within
   `thread-deadline-ms`; the call is then cancelled, which interrupts it."
  [interrupted? f]
  (let [call (future
               (when interrupted? (.interrupt (Thread/currentThread)))
               (try
                 (let [result (f)]
                   [result (Thread/interrupted)])
                 (finally (Thread/interrupted))))
        out  (deref call thread-deadline-ms ::hung)]
    (if (= ::hung out)
      (do (future-cancel call) [::hung false])
      out)))

(defn ^{:stratum 1} outside-file!
  "A file outside every checkout holding TEXT. Returns its path."
  [text]
  (let [path (temp-dirs/temp-file! outside-prefix ".clj")]
    (spit path text)
    path))

(defn ^{:stratum 1} outside-dir!
  "An empty directory outside every checkout. Returns its path."
  []
  (temp-dirs/temp-dir! outside-prefix))

(defn ^{:stratum 1} attempt
  "A repo whose base commit holds CONFIG (none when nil), src/a.clj,
   src/old.clj and notes.md, with an attempt committed on top that changes
   src/a.clj and notes.md: [dir base]."
  [config]
  (let [dir  (temp-git-repo
              (cond-> {"src/a.clj" "(ns a)\n" "src/old.clj" old-text "notes.md" "notes\n"}
                config (assoc ".miniforge/config.edn" config)))
        base (head-of dir)]
    (persist-attempt! dir {"src/a.clj" "(ns a)  \n" "notes.md" "more notes\n"})
    [dir base]))

(defn ^{:stratum 1} undecodable-attempt
  "A repo whose base commit holds CONFIG and src/<U+FFFD>.clj, with a
   file beside it, untracked, named src/<byte 0xff>.clj, which no UTF-8
   text can name, where `undecodable-names?`: [dir base]."
  [config]
  (let [dir  (temp-git-repo {".miniforge/config.edn" config "src/\uFFFD.clj" "(ns kept)\n"})
        base (head-of dir)]
    (shell/sh "sh" "-c" "printf '(ns odd)\\n' > \"src/$(printf '\\377').clj\"" :dir dir)
    [dir base]))

(defn ^{:stratum 1} without-blocking
  "F's result, or ::blocked when it has not returned within
   `fifo-read-deadline-ms`. A reader blocked on FIFO is then released by
   opening FIFO read-write, which does not wait for a reader of its own."
  [fifo f]
  (let [result (deref (future (f)) fifo-read-deadline-ms ::blocked)]
    (when (= ::blocked result)
      (.close (java.io.RandomAccessFile. ^String fifo "rw")))
    result))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} linked-attempt
  "`attempt` with CONFIG, and these changes beside it, untracked: a
   symbolic and a hard link to a file outside the checkout, a link to the
   unchanged src/old.clj, and a regular file named src/old.clj<CR>:
   [dir base outside]."
  [config]
  (let [[dir base] (attempt config)
        outside    (outside-file! outside-text)]
    (link! dir "src/outside.clj" outside)
    (link! dir "src/alias.clj" "old.clj")
    (Files/createLink (.toPath (io/file dir "src/hard.clj")) (.toPath (io/file outside)))
    (spit (io/file dir "src/old.clj\r") "(ns cr)\n")
    [dir base outside]))
