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
(ns ai.miniforge.agent.artifact-session-command-test
  "Resolution of the MCP context server and PreToolUse hook commands from
   the directory the running code was loaded from and the binaries on PATH."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.agent.artifact-session.cli-config :as cli-config]
   [ai.miniforge.agent.artifact-session.own-checkout :as own-checkout]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest testing is]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

;; Fixtures
(def ^{:stratum 0} ^:private env-override?
  "The env overrides win over every case below; skip when either is set."
  (some? (or (System/getenv "MINIFORGE_CMD")
             (System/getenv "MINIFORGE_MCP_CMD"))))

(def ^{:stratum 0} ^:private miniforge-bb-edn
  "A bb.edn defining the task the hook command runs, as miniforge's does."
  "{:tasks {miniforge {:task (println :cli)}}}")

(def ^{:stratum 0} ^:private server-bb-edn
  "Where miniforge keeps the context server's own config."
  "bases/mcp-context-server/bb.edn")

(def ^{:stratum 0} ^:private user-bb-edn
  "A user repository's own bb.edn."
  "{:tasks {test {:task (shell \"make test\")}}}")

(defn- ^{:stratum 0} temp-dir!
  "Create a temp directory and return its canonical File."
  []
  (.getCanonicalFile
   (.toFile (Files/createTempDirectory "mf-command-test-"
                                       (into-array FileAttribute [])))))

(defn- ^{:stratum 0} write-file!
  "Write `content` to `root`/`rel-path`, creating parent directories."
  [root rel-path content]
  (let [f (io/file root rel-path)]
    (io/make-parents f)
    (spit f content)
    f))

(defn- ^{:stratum 0} delete-tree!
  "Delete `root` and everything under it."
  [root]
  (doseq [f (reverse (file-seq root))]
    (io/delete-file f true)))

(defn- ^{:stratum 0} resolve-from
  "Resolve the server and hook commands as if the running code had been
   loaded from `dir` (nil: not from a file), with only the commands in the
   set `on-path` found on PATH."
  [dir on-path]
  (with-redefs [own-checkout/code-dir (constantly (some-> dir io/file))
                cli-config/command-on-path? on-path]
    {:server (session/server-command "/tmp/artifacts" nil)
     :hook   (session/resolve-miniforge-command)}))

(defn- ^{:stratum 0} with-user-dir
  "Call `f` with the user.dir property set to `dir`, then put it back."
  [dir f]
  (let [original (System/getProperty "user.dir")]
    (try
      (System/setProperty "user.dir" (str dir))
      (f)
      (finally
        (System/setProperty "user.dir" original)))))

(deftest ^{:stratum 0} command-on-path-uses-fs-which-test
  (testing "PATH lookup goes through fs/which, not the `which` binary Windows lacks"
    (with-redefs [fs/which (fn [cmd & _] (when (= cmd "miniforge-fake-cmd") "/opt/fake/bin/miniforge-fake-cmd"))]
      (is (true? (session/command-on-path? "miniforge-fake-cmd")))
      (is (false? (session/command-on-path? "sh")) "found by `which`, not by fs/which")))
  (testing "a missing command name is not on PATH"
    (is (false? (session/command-on-path? nil)))))

(deftest ^{:stratum 0} test-the-code-dir-is-where-this-namespace-was-loaded-from
  (testing "given this namespace loaded from a source file → that file's directory"
    (is (= (.getCanonicalFile (.getParentFile (io/file (.toURI (io/resource own-checkout/own-source)))))
           (own-checkout/code-dir)))
    (is (= "artifact_session" (.getName (own-checkout/code-dir)))))
  (testing "given the source in a jar, or not found → nil"
    (with-redefs [io/resource (constantly (java.net.URL. (str "jar:file:/x/mf.jar!/" own-checkout/own-source)))]
      (is (nil? (own-checkout/code-dir))))
    (with-redefs [io/resource (constantly nil)]
      (is (nil? (own-checkout/code-dir))))))

;------------------------------------------------------------------------------ Layer 1

;; A user repository's bb.edn is not miniforge's
(deftest ^{:stratum 1} user-repo-bb-edn-is-not-used-test
  (when-not env-override?
    (testing "a repo with its own bb.edn resolves to the installed mf binary"
      (let [root (temp-dir!)]
        (try
          (write-file! root "bb.edn" user-bb-edn)
          (let [{:keys [server hook]} (resolve-from (io/file root "src") #{"mf"})]
            (is (= {:command "mf"
                    :args ["context-server" "--artifact-dir" "/tmp/artifacts"]}
                   server))
            (is (= ["mf"] hook)))
          (finally (delete-tree! root)))))))

(deftest ^{:stratum 1} unparseable-bb-edn-is-not-used-test
  (when-not env-override?
    (testing "a bb.edn that does not parse is skipped"
      (let [root (temp-dir!)]
        (try
          (write-file! root "bb.edn" "{:tasks {unbalanced")
          (is (= ["mf"] (:hook (resolve-from root #{"mf"}))))
          (finally (delete-tree! root)))))))

(deftest ^{:stratum 1} checkout-without-the-server-config-is-not-used-test
  (when-not env-override?
    (testing "given a miniforge task and no config for the context server → the installed mf binary"
      (let [root (temp-dir!)]
        (try
          (write-file! root "bb.edn" miniforge-bb-edn)
          (let [{:keys [server hook]} (resolve-from root #{"mf"})]
            (is (= "mf" (:command server)))
            (is (= ["mf"] hook)))
          (finally (delete-tree! root)))))))

(deftest ^{:stratum 1} miniforge-bb-edn-above-user-bb-edn-wins-test
  (when-not env-override?
    (testing "the walk skips a user bb.edn and finds miniforge's further up"
      (let [root (temp-dir!)
            root-path (.getPath root)]
        (try
          (write-file! root "bb.edn" miniforge-bb-edn)
          (write-file! root server-bb-edn "{}")
          (write-file! root "nested/bb.edn" user-bb-edn)
          (let [{:keys [server hook]} (resolve-from (io/file root "nested") #{"mf"})]
            (is (= "bb" (:command server)))
            (is (= ["--config" (str root-path "/" server-bb-edn) "mcp-context-server"
                    "--artifact-dir" "/tmp/artifacts"]
                   (:args server)))
            (is (= ["bb" "--config" (str root-path "/bb.edn")
                    "--deps-root" root-path "miniforge"]
                   hook)))
          (finally (delete-tree! root)))))))

;; Where miniforge runs plays no part
(deftest ^{:stratum 1} test-a-checkout-miniforge-runs-in-is-not-its-own
  (when-not env-override?
    (testing "given the directory miniforge runs in shaped as its checkout, and code not loaded from a file → the installed mf binary"
      (let [root (temp-dir!)]
        (try
          (write-file! root "bb.edn" miniforge-bb-edn)
          (write-file! root server-bb-edn "{}")
          (let [{:keys [server hook]} (with-user-dir root #(resolve-from nil #{"mf"}))]
            (is (= "mf" (:command server)))
            (is (= ["mf"] hook)))
          (finally (delete-tree! root)))))))

;; Installed binaries, no bb.edn
(deftest ^{:stratum 1} hook-uses-installed-mf-binary-test
  (when-not env-override?
    (testing "Homebrew, scoop and install:local install the binary as mf"
      (let [root (temp-dir!)]
        (try
          (let [{:keys [server hook]} (resolve-from root #{"mf"})]
            (is (= "mf" (:command server)))
            (is (= ["mf"] hook)))
          (finally (delete-tree! root)))))))

(deftest ^{:stratum 1} miniforge-binary-name-still-resolves-test
  (when-not env-override?
    (testing "a binary installed as miniforge is used when mf is absent"
      (let [root (temp-dir!)]
        (try
          (let [{:keys [server hook]} (resolve-from root #{"miniforge"})]
            (is (= "miniforge" (:command server)))
            (is (= ["miniforge"] hook)))
          (finally (delete-tree! root)))))))
