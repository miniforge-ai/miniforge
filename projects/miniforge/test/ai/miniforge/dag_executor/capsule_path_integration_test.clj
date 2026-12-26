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
(ns ai.miniforge.dag-executor.capsule-path-integration-test
  "On a real Podman, in each local task image, a capsule whose PATH starts
   with a directory the task writes, holding a git that prints a clean
   config listing, runs neither the listing nor a credentialed command
   with that git. It runs only where Podman answers and the image is
   local, never pulls, and creates one container per image under a name
   of its own, as uid 1000, which it removes. The token is a fake."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli :as oci-cli]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} podman (descriptor/make-descriptor {:runtime-kind :podman}))

(def ^{:stratum 0} images
  "The task images built from this repository's Dockerfiles, with git."
  ["docker.io/miniforge/task-runner:latest" "docker.io/miniforge/task-runner-clojure:latest"])

(def ^{:stratum 0} runtime-timeout-ms 60000)

(def ^{:stratum 0} exec-timeout-ms 30000)

(def ^{:stratum 0} clone-url "https://example.test/o/r.git")

(def ^{:stratum 0} workspace "/tmp/ws")

(def ^{:stratum 0} planted-dir
  "A directory the task writes, first in the capsule's PATH."
  "/tmp/planted-bin")

(def ^{:stratum 0} ran-marker
  "The file the planted git creates when it runs."
  "/tmp/planted-bin/ran")

(def ^{:stratum 0} container-user "1000:1000")

(def ^{:stratum 0} container-life-seconds "300")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} capsule-path
  "The capsule env's PATH entry: `planted-dir`, then the image's own directories."
  (str "PATH=" planted-dir ":/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"))

(def ^{:stratum 1} clone-script
  "A bare repository with one commit, cloned to `workspace`, origin then
   pointed at `clone-url`. Runs before the planted git exists."
  (str "set -e; export HOME=/tmp; git init -q --bare /tmp/r.git; git init -q /tmp/seed; cd /tmp/seed;"
       " git -c user.email=t@t -c user.name=t commit -q --allow-empty -m seed; git push -q /tmp/r.git HEAD:main;"
       " git clone -q --branch main -- file:///tmp/r.git " workspace "; cd " workspace ";"
       " git remote set-url origin " clone-url))

(def ^{:stratum 1} plant-script
  "A git in `planted-dir` that creates `ran-marker` and prints a listing
   with only origin, as `git config --list --show-scope -z` would."
  (str "set -e; mkdir -p " planted-dir "; printf '%s\\n' '#!/bin/sh' 'touch " ran-marker "'"
       " \"printf 'local\\\\000remote.origin.url\\\\n" clone-url "\\\\000'\" > " planted-dir "/git;"
       " chmod +x " planted-dir "/git"))

(defn- ^{:stratum 1} runtime
  [& argv]
  (apply oci-run/run-runtime-timed runtime-timeout-ms podman argv))

(defn- ^{:stratum 1} credentialed
  "execute! COMMAND in the workspace of CONTAINER through EXECUTOR, with a
   fake token in its env."
  [executor container command]
  (proto/execute! executor container command {:credential-env? true :env {"GH_TOKEN" "fake-token-0000"}
                                              :workdir workspace :timeout-ms exec-timeout-ms}))

(defn- ^{:stratum 1} planted-git-ran?
  "Whether `ran-marker` exists in CONTAINER, checked with the image's sh."
  [container]
  (zero? (:exit (oci-run/run-runtime-timed runtime-timeout-ms podman
                                           "exec" container "/bin/sh" "-c" (str "[ -e " ran-marker " ]")))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-a-git-planted-first-in-the-capsule-path-is-never-run
  (doseq [image images
          :when (zero? (:exit (runtime "image" "exists" image)))]
    (let [container (str "mf-capsule-path-" (subs (str (random-uuid)) 0 8))
          executor  (oci-cli/create-oci-cli-executor {:runtime-kind :podman})]
      (try
        (is (zero? (:exit (runtime "run" "-d" "--name" container "--user" container-user "--pull=never"
                                   "-e" capsule-path image "sleep" container-life-seconds))))
        (is (zero? (:exit (runtime "exec" container "/bin/sh" "-c" clone-script))) image)
        (is (zero? (:exit (runtime "exec" container "/bin/sh" "-c" plant-script))) image)
        (is (zero? (:exit (runtime "exec" container "/bin/sh" "-c" (str planted-dir "/git config")))) image)
        (is (planted-git-ran? container) (str image ": the planted git runs when called by its path"))
        (runtime "exec" container "rm" "-f" ran-marker)
        (reset! (:git-remotes executor) {container {:clone-url clone-url}})
        (testing "given a clean workspace → the listing and the command run the image's git"
          (let [r (credentialed executor container ["git" "status" "--porcelain"])]
            (is (= 0 (get-in r [:data :exit-code])) (str image " " (pr-str r)))
            (is (not (planted-git-ran? container)) image)))
        (testing "given the workspace sets a key outside the allowlist → refused by the image's git,
                  which the planted listing would have hidden"
          (is (zero? (:exit (runtime "exec" "-w" workspace container "/usr/bin/git" "config" "core.hooksPath"
                                     "/tmp/hooks"))))
          (let [r (credentialed executor container ["git" "status"])]
            (is (= :workspace-config-refused (get-in r [:error :code])) (str image " " (pr-str r)))
            (is (not (planted-git-ran? container)) image)))
        (finally
          (runtime "rm" "-f" "-t" "0" container))))))

(comment (clojure.test/run-tests 'ai.miniforge.dag-executor.capsule-path-integration-test))
