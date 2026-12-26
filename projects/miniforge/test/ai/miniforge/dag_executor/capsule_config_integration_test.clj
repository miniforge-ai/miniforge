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
(ns ai.miniforge.dag-executor.capsule-config-integration-test
  "On a real Podman, in each local task image, a command with a credential
   in its env runs in a workspace that git cloned, with the locks applied,
   and in a directory in no repository. It is refused in a nested
   repository, or once the workspace, that sets a key outside the
   allowlist. It
   runs only where Podman answers and the image is local, never pulls, and
   creates one container per image under a name of its own, as uid 1000,
   which it removes. The token is a fake."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} podman (descriptor/make-descriptor {:runtime-kind :podman}))

(def ^{:stratum 0} images
  "The task images built from this repository's Dockerfiles, with git."
  ["docker.io/miniforge/task-runner:latest" "docker.io/miniforge/task-runner-clojure:latest"])

(def ^{:stratum 0} runtime-timeout-ms 60000)

(def ^{:stratum 0} exec-timeout-ms 30000)

(def ^{:stratum 0} clone-url
  "The URL origin is set to after the clone, as the bootstrap's https
   clone leaves it."
  "https://example.test/o/r.git")

(def ^{:stratum 0} workspace "/tmp/ws")

(def ^{:stratum 0} fake-token-env {"GH_TOKEN" "fake-token-0000"})

(def ^{:stratum 0} planted "/tmp/planted-value-4242")

(def ^{:stratum 0} container-user
  "The uid and gid a task capsule runs as."
  "1000:1000")

(def ^{:stratum 0} container-life-seconds
  "How long the test container sleeps, longer than the test runs. The
   finally block removes it sooner."
  "300")

(def ^{:stratum 0} http-url
  "An http URL on a closed local port, which the http lock refuses before
   any connection."
  "http://127.0.0.1:9/r.git")

(def ^{:stratum 0} http-refusal
  "What git prints when the protocol locks refuse the http transport."
  "transport 'http' not allowed")

(def ^{:stratum 0} recursion-off "false")

(def ^{:stratum 0} refused-finding
  "The scope and key the refusal names for the planted hooks path."
  "local core.hookspath")

(def ^{:stratum 0} fresh-dir
  "A directory in no repository, as release's gh commands run in."
  "/tmp/fresh")

(def ^{:stratum 0} nested-repo
  "A repository the task made inside the workspace."
  "/tmp/ws/nested")

(def ^{:stratum 0} legacy-repos
  "Repositories the task made with an empty .git/config, whose origin is
   in a .git/remotes or a .git/branches file, each [dir file content]."
  [["/tmp/ws/legacy-remotes" "remotes/origin" "URL: https://elsewhere.invalid/r.git"]
   ["/tmp/ws/legacy-branches" "branches/origin" "https://elsewhere.invalid/r.git"]])

(def ^{:stratum 0} legacy-url-host "elsewhere.invalid")

(def ^{:stratum 0} no-origin-finding "remote.origin.url")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} clone-script
  "A bare repository with one commit, cloned to `workspace` as the
   bootstrap clones, with its identity set, then origin pointed at
   `clone-url`."
  (str "set -e; export HOME=/tmp; git init -q --bare /tmp/r.git; git init -q /tmp/seed; cd /tmp/seed;"
       " git -c user.email=t@t -c user.name=t commit -q --allow-empty -m seed; git push -q /tmp/r.git HEAD:main;"
       " git clone -q --branch main -- file:///tmp/r.git " workspace "; cd " workspace ";"
       " git config user.email miniforge@miniforge.ai; git config user.name miniforge;"
       " git remote set-url origin " clone-url))

(def ^{:stratum 1} nested-script
  "`fresh-dir`, `nested-repo` with the planted hooks path in its config,
   and `legacy-repos`."
  (str "set -e; export HOME=/tmp; mkdir -p " fresh-dir "; git init -q " nested-repo ";"
       " git -C " nested-repo " config core.hooksPath " planted ";"
       (str/join (for [[dir file content] legacy-repos]
                   (str " git init -q " dir "; : > " dir "/.git/config; mkdir -p " dir "/.git/remotes "
                        dir "/.git/branches; printf '%s\\n' '" content "' > " dir "/.git/" file ";")))))

(defn- ^{:stratum 1} runtime
  [& argv]
  (apply oci-run/run-runtime-timed runtime-timeout-ms podman argv))

(defn- ^{:stratum 1} credentialed
  "execute! COMMAND in WORKDIR, by default the workspace, of CONTAINER
   through EXECUTOR, with a fake token in its env."
  ([executor container command] (credentialed executor container command workspace))
  ([executor container command workdir]
   (proto/execute! executor container command {:credential-env? true :env fake-token-env
                                               :workdir workdir :timeout-ms exec-timeout-ms})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-a-cloned-workspace-runs-locked-and-a-planted-key-refuses
  (doseq [image images
          :when (zero? (:exit (runtime "image" "exists" image)))]
    (let [container (str "mf-capsule-config-" (subs (str (random-uuid)) 0 8))
          executor  (oci-cli/create-oci-cli-executor {:runtime-kind :podman})]
      (try
        (is (zero? (:exit (runtime "run" "-d" "--name" container "--user" container-user "--pull=never"
                                   image "sleep" container-life-seconds))))
        (is (zero? (:exit (runtime "exec" container "sh" "-c" clone-script))) image)
        ;; As acquire records it: the clone URL and the workspace, where the
        ;; config check lists the config.
        (reset! (:git-remotes executor) {container {:clone-url clone-url :workdir workspace}})
        (testing "given the config git clone and the bootstrap leave → the command runs, with submodule
                  recursion off and the http transport refused"
          (let [recursion (credentialed executor container ["git" "config" "--get" "submodule.recurse"])
                http      (credentialed executor container ["git" "ls-remote" http-url])]
            (is (= [0 recursion-off] [(get-in recursion [:data :exit-code])
                                      (str/trim (get-in recursion [:data :stdout] ""))])
                (str image " " (pr-str recursion)))
            (is (str/includes? (get-in http [:data :stderr] "") http-refusal)
                (str image " " (pr-str http)))))
        (testing "given a command in a directory in no repository → it runs; given one in a nested
                  repository that sets a key outside the allowlist → refused, naming it"
          (is (zero? (:exit (runtime "exec" container "sh" "-c" nested-script))))
          (let [fresh  (credentialed executor container ["git" "config" "--get" "submodule.recurse"] fresh-dir)
                nested (credentialed executor container ["git" "status"] nested-repo)]
            (is (= 0 (get-in fresh [:data :exit-code])) (str image " " (pr-str fresh)))
            (is (= :workspace-config-refused (get-in nested [:error :code])) (str image " " (pr-str nested)))
            (is (str/includes? (get-in nested [:error :message] "") refused-finding))))
        (testing "given a command in a repository with an empty config whose origin is in a
                  .git/remotes or .git/branches file, which git reads → refused, as one with no origin"
          (doseq [[dir] legacy-repos]
            (let [url (runtime "exec" "-w" dir container "git" "ls-remote" "--get-url" "origin")
                  r   (credentialed executor container ["git" "status"] dir)]
              (is (str/includes? (str (:out url)) legacy-url-host) (str image " " dir " " (pr-str url)))
              (is (= :workspace-config-refused (get-in r [:error :code])) (str image " " dir " " (pr-str r)))
              (is (str/includes? (get-in r [:error :message] "") no-origin-finding) (str image " " dir)))))
        (testing "given the workspace sets a key outside the allowlist → refused, naming it, without its value"
          (is (zero? (:exit (runtime "exec" "-w" workspace container "git" "config" "core.hooksPath" planted))))
          (let [r (credentialed executor container ["git" "status"])]
            (is (= :workspace-config-refused (get-in r [:error :code])) (str image " " (pr-str r)))
            (is (str/includes? (get-in r [:error :message] "") refused-finding))
            (is (not (str/includes? (pr-str r) planted)))))
        (finally
          (runtime "rm" "-f" "-t" "0" container))))))

(comment (clojure.test/run-tests 'ai.miniforge.dag-executor.capsule-config-integration-test))
