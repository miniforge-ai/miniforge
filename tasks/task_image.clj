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
(ns task-image
  "Builds a dag-executor task image from its bundled Dockerfile with
   Podman, running the same `build -t <image> -f <Dockerfile> <context>`
   as the executor's `build-image!`. CI builds the `:minimal` image before
   the project integration tests: their capsule tests print SKIP without
   it, and never build or pull it themselves."
  (:require
   [babashka.process :as p]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [task-messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resources-dir
  "The dag-executor's resource root, which holds images.edn and the
   Dockerfiles its `:dockerfile` paths name."
  "components/dag-executor/resources")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} images-file
  "The executor's task image table, read as a file under `resources-dir`."
  (str resources-dir "/config/dag-executor/runtime/images.edn"))

(defn ^{:stratum 1} build-command
  "The Podman argv that builds `image-key`'s image from `images`, the
   parsed images.edn: its reference as the tag, its Dockerfile under
   `resources-dir`, and that file's directory as the build context, as
   `build-image!` sends it. nil when `images` has no Dockerfile for the
   key."
  [images image-key]
  (let [{:keys [image dockerfile]} (get images image-key)]
    (when (and image dockerfile)
      (let [file (io/file resources-dir dockerfile)]
        ["podman" "build" "-t" image "-f" (str file) (str (.getParentFile file))]))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} build!
  "Prints Podman's version and builds `image-key`'s task image. A key
   with no Dockerfile in images.edn prints why and exits 1; a build that
   fails throws, as `p/shell` does on a non-zero exit."
  [image-key]
  (if-let [command (build-command (edn/read-string (slurp images-file)) image-key)]
    (do (p/shell "podman" "--version")
        (apply p/shell command))
    (do (binding [*out* *err*]
          (println (msg/t :task-image/no-dockerfile {:key image-key :file images-file})))
        (System/exit 1))))
