;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under Apache 2.0.
(ns ai.miniforge.dag-executor.capsule-git-workdir-test
  "A real Podman capsule, acquired by the OCI executor with a repo URL,
   clones it and can run git in its workdir, which Podman mounts as a
   root-owned tmpfs while the capsule runs as uid 1000. The repo is served
   over git's dumb HTTP protocol by a server in this process. Runs only where
   Podman and the minimal task image are already present: it never pulls or
   builds an image."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [org.httpkit.server :as http])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} image
  "The minimal task image (`runtime/images.edn` :minimal), used only when it
   is already present."
  (images/image :minimal))

(defn- ^{:stratum 0} podman
  "The podman executable: MINIFORGE_TEST_PODMAN, else a usual install path."
  []
  (or (System/getenv "MINIFORGE_TEST_PODMAN")
      (some #(when (.canExecute (io/file %)) %)
            ["/opt/podman/bin/podman" "/usr/bin/podman" "/usr/local/bin/podman" "/opt/homebrew/bin/podman"])))

(defn- ^{:stratum 0} git! [dir & args]
  (apply shell/sh "git" "-c" "user.name=t" "-c" "user.email=t@example.com" "-c" "commit.gpgsign=false"
         "-c" "core.hooksPath=/dev/null" (concat args [:dir dir])))

;; The address `host.containers.internal` reaches differs by host. On macOS
;; the Podman machine forwards it to the Mac's loopback, so 127.0.0.1 keeps
;; the server off the LAN. On Linux, rootless Podman 5 networks containers
;; through pasta, which delivers a connection to that name at the host's own
;; address, not its loopback, so a server on 127.0.0.1 refuses the clone.
(defn- ^{:stratum 0} server-ip
  "The address the test's git server listens on: 0.0.0.0 on Linux, else
   127.0.0.1."
  []
  (if (str/starts-with? (System/getProperty "os.name") "Linux") "0.0.0.0" "127.0.0.1"))

(defn- ^{:stratum 0} file-handler
  "Serves the files under `root`, and nothing else, by request path."
  [root]
  (fn [{:keys [uri]}]
    (let [f (io/file root (subs uri 1))]
      (if (and (.isFile f) (str/starts-with? (.getCanonicalPath f) (.getCanonicalPath (io/file root))))
        {:status 200 :body f}
        {:status 404}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} image-present? [executable]
  (zero? (:exit (shell/sh executable "image" "exists" image))))

(defn- ^{:stratum 1} served-repo!
  "A bare repo with one commit on main under a new temp dir, ready for dumb
   HTTP. Returns [root head-sha]."
  []
  (let [root (str (Files/createTempDirectory "capsule-git-workdir" (make-array FileAttribute 0)))]
    (git! root "init" "-q" "-b" "main" "src")
    (git! (str root "/src") "commit" "-q" "--allow-empty" "-m" "init")
    (git! root "clone" "-q" "--bare" "src" "repo.git")
    (git! (str root "/repo.git") "update-server-info")
    [root (str/trim (:out (git! (str root "/src") "rev-parse" "HEAD")))]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-podman-capsule-runs-git-in-its-cloned-workdir
  (let [executable (podman)]
    (if-not (and executable (image-present? executable))
      (println "SKIP capsule-git-workdir-test: podman or" image "is not present")
      (let [[root head] (served-repo!)
            server (http/run-server (file-handler root) {:ip (server-ip) :port 0 :legacy-return-value? false})
            url (str "http://host.containers.internal:" (http/server-port server) "/repo.git")
            executor (oci-cli/create-oci-cli-executor {:runtime-kind :podman :executable executable :image image})]
        (try
          (let [acquired (proto/acquire-environment! executor (random-uuid)
                                                     {:workdir "/workspace" :trust-level :trusted
                                                      :repo-url url :branch "main"})
                env-id (get-in acquired [:data :environment-id])
                git! (fn [& args] (:data (proto/execute! executor env-id (into ["git" "-C" "/workspace"] args)
                                                         {:timeout-ms 30000})))]
            (when (is (:ok? acquired) (pr-str acquired))
              (try
                (testing "given the clone → the repo's commit, and git status works as uid 1000"
                  (is (= head (str/trim (:stdout (git! "rev-parse" "HEAD")))))
                  (is (= [0 ""] ((juxt :exit-code :stdout) (git! "status" "--porcelain")))))
                (testing "given safe.directory → the workdir alone, from command-scope config"
                  (is (= "command\t/workspace\n" (:stdout (git! "config" "--show-scope" "--get-all" "safe.directory")))))
                (testing "given a change → added and committed"
                  (is (zero? (:exit-code (:data (proto/execute! executor env-id ["sh" "-c" "echo x > /workspace/f"]
                                                                {:timeout-ms 30000})))))
                  (is (zero? (:exit-code (git! "add" "-A"))))
                  (is (zero? (:exit-code (git! "commit" "-q" "-m" "x"))) "with the identity bootstrap set"))
                (finally
                  (proto/release-environment! executor env-id)))))
          (finally
            @(http/server-stop! server)
            (shell/sh "rm" "-rf" root)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.capsule-git-workdir-test)
  :leave-this-here)
