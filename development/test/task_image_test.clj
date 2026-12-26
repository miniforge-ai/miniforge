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
(ns task-image-test
  "CI builds the :minimal task image so the capsule integration tests run
   instead of printing SKIP. The build must use the executor's image
   reference, its Dockerfile, and that file's directory as the context."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]
   [task-image :as sut]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} images
  "images.edn as the repository ships it."
  (edn/read-string (slurp sut/images-file)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-minimal-image-builds-from-its-bundled-dockerfile
  (testing "given the shipped images.edn → Podman tags the :minimal reference and builds its Dockerfile in that file's directory"
    (is (= ["podman" "build" "-t" (get-in images [:minimal :image])
            "-f" "components/dag-executor/resources/executor/docker/Dockerfile.task-runner"
            "components/dag-executor/resources/executor/docker"]
           (sut/build-command images :minimal)))
    (is (.isFile (io/file (nth (sut/build-command images :minimal) 5))))))

(deftest ^{:stratum 1} test-a-key-without-a-dockerfile-gives-no-command
  (testing "given the :default entry, an image with no Dockerfile → no command"
    (is (nil? (sut/build-command images :default))))
  (testing "given a key images.edn lacks → no command"
    (is (nil? (sut/build-command images :absent)))))
