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
(ns ai.miniforge.release-executor.image-git-version-test
  "A guard on the git of each task image a release push runs in. Git 2.54
   and later run hooks defined in config (hook.<name>.command), and
   core.hooksPath=/dev/null, which `git-env/hook-free-env` sets, does not
   turn them off. An image's git version is fixed by its Dockerfile's
   base: the base's distribution release fixes the version its package
   manager installs. So each base is recorded here with the git measured
   in an image built from it, and a new base fails until it is measured."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} measured-git
  "The output of `git --version` in an image built from each base, keyed
   by the Dockerfile's FROM reference. Measured 2026-12-25."
  {"docker.io/library/alpine:3.19@sha256:6baf43584bcb78f2e5847d1de515f23499913ac9f12bdf834811a3145eb11ca1"
   "2.43.7"
   "docker.io/library/eclipse-temurin:21-jdk@sha256:a23dfdaf46f0fed2a5332565fe504fc02cfe0149ca68f6a58722ab96020cf68d"
   "2.53.0"})

(def ^{:stratum 0} config-hooks-since
  "The first git version, [major minor], that runs hooks defined in config."
  [2 54])

(defn- ^{:stratum 0} base-image
  "The image DOCKERFILE's last FROM names: the base of the stage it ships."
  [dockerfile]
  (last (map second (re-seq #"(?m)^FROM\s+(\S+)" dockerfile))))

(defn- ^{:stratum 0} major-minor
  "VERSION, \"2.53.0\", as [2 53]."
  [version]
  (mapv parse-long (take 2 (str/split version #"\."))))

(defn- ^{:stratum 0} unmeasured
  "The failure text for IMAGE-KEY, whose Dockerfile's base BASE has no
   recorded git version."
  [image-key base]
  (str image-key "'s base " base " has no measured git version. Build the image, run "
       "`podman run --rm --entrypoint git <image> --version`, and add the version to measured-git."))

(defn- ^{:stratum 0} config-hooks-run
  "The failure text for IMAGE-KEY, whose base BASE has git VERSION."
  [image-key base version]
  (str image-key " has git " version ", from " base ". Git 2.54 and later run hooks defined in config "
       "(hook.<name>.command), which core.hooksPath=/dev/null does not turn off. Git 2.54 has no "
       "switch for all of them, only hook.<name>.enabled=false for each name. Before a release push "
       "runs in this image, make the push set hook.<name>.enabled=false for each name the workspace's "
       "config defines, or refuse a push whose workspace defines one, as the host push does "
       "(git/config-hooks-failure)."))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} runs-config-hooks?
  "Whether git VERSION runs hooks defined in config."
  [version]
  (not (neg? (compare (major-minor version) config-hooks-since))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} each-push-image-runs-git-before-config-hooks-test
  (testing "the check reads versions as git numbers them"
    (is (not (runs-config-hooks? "2.53.0")))
    (is (runs-config-hooks? "2.54.0"))
    (is (runs-config-hooks? "3.0.0")))
  (is (seq dag/task-runner-images) "the task images a release push runs in")
  (doseq [[image-key {:keys [dockerfile]}] dag/task-runner-images
          :let [base    (base-image (slurp (io/resource dockerfile)))
                version (get measured-git base)]]
    (testing (str image-key)
      (is (some? version) (unmeasured image-key base))
      (when version
        (is (not (runs-config-hooks? version)) (config-hooks-run image-key base version))))))

(comment ::image-git-version-test)
