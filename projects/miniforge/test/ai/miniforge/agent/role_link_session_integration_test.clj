;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent.role-link-session-integration-test
  "Whole sessions, created, configured and cleaned up, with a role link
   that leads to a config the session writes, and with a relative workdir
   that is a link."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io File)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private project-config
  "A Codex config of the project's own that holds only a blank line: the
   cleanup of the session's block alone would leave nothing and delete it."
  "\n")

(def ^{:stratum 0} ^:private behind-relative-workdir
  "Code for a JVM to run: print the file behind the implement role link,
   recorded from the relative workdir `repo`."
  "(require '[ai.miniforge.agent.artifact-session.readers :as r]) (prn (-> (r/role-file-bytes \"repo\") :implement :behind :file))")

(defn- ^{:stratum 0} git-init!
  "Make `dir` a git repository, with no GIT_ variable of the test's own."
  [dir]
  (shell/sh "git" "init" "-q" (str dir) :env (into {} (remove #(str/starts-with? (key %) "GIT_") (System/getenv)))))

(defn- ^{:stratum 0} write-through-link!
  "An agent that writes its role file in `worktree`, through the link there."
  [worktree]
  (spit (str (fs/path worktree ".miniforge" "implement.edn")) "{:session true}"))

(defn- ^{:stratum 0} absolute-classpath
  "This JVM's classpath with each entry made absolute, for a JVM started
   in another directory."
  []
  (let [entries (str/split (System/getProperty "java.class.path") (re-pattern File/pathSeparator))]
    (str/join File/pathSeparator (map (comp str fs/absolutize) entries))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} config-after-session
  "The Codex config of a worktree whose implement role file links to
   it, after a session that `agent!` worked in."
  [agent!]
  (fs/with-temp-dir [worktree {}]
    (let [config (fs/path worktree ".codex" "config.toml")]
      (git-init! worktree)
      (fs/create-dirs (fs/parent config))
      (spit (str config) project-config)
      (fs/create-dirs (fs/path worktree ".miniforge"))
      (fs/create-sym-link (fs/path worktree ".miniforge" "implement.edn") "../.codex/config.toml")
      (let [s (session/write-mcp-config! (assoc (session/create-session! {:workdir (str worktree)}) :role :implementer))]
        (agent! worktree)
        (session/cleanup-session! s))
      (slurp (str config)))))

(defn- ^{:stratum 1} recorded-from-relative-workdir
  "Run a JVM in `base` that records the role files of the workdir `repo`:
   its exit code and what it printed."
  [base]
  (let [java (str (fs/path (System/getProperty "java.home") "bin" "java"))]
    (shell/sh java "-cp" (absolute-classpath) "clojure.main" "-e" behind-relative-workdir :dir (str base))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-config-a-role-link-leads-to-is-put-back-test
  (doseq [[agent! what] [[(constantly nil) "makes no edit"] [write-through-link! "writes its role file through the link"]]]
    (testing (str "the implement role file links to the project's .codex/config.toml, and the agent " what " → cleanup leaves the project's config")
      (is (= project-config (config-after-session agent!))))))

(deftest ^{:stratum 2} a-role-link-under-a-relative-workdir-link-test
  (testing "the workdir is the relative link repo -> real, and real/.miniforge links to generated, not made yet → the file behind it is recorded"
    (fs/with-temp-dir [base {}]
      (fs/create-dirs (fs/path base "real"))
      (fs/create-sym-link (fs/path base "repo") "real")
      (fs/create-sym-link (fs/path base "real" ".miniforge") "generated")
      (let [{:keys [exit out err]} (recorded-from-relative-workdir base)]
        (is (= 0 exit) err)
        (is (= (pr-str (str (fs/path (fs/real-path base) "real" "generated" "implement.edn"))) (str/trim out)))))))
