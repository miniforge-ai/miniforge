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
(ns ai.miniforge.agent-environment-kubernetes.boundary.staging
  "One protected POSIX runtime directory dedicated to local workers in a single PID namespace."
  (:require
   [ai.miniforge.agent-environment-kubernetes.messages :as msg]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.runtime-signing.interface :as signing]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io IOException)
   (java.lang ProcessHandle)
   (java.nio.file Files LinkOption OpenOption Path StandardOpenOption)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} private? [^Path directory]
  (and (instance? Path directory)
       (= directory (durability/private-directory! (.toFile directory) (signing/process-owner)))))

(defn- ^{:stratum 0} orphan? [^Path file]
  (let [[_ worker suffix] (re-matches #"mfs-transport-([1-9][0-9]{0,9})-([a-f0-9-]{36})\.json" (str (.getFileName file)))]
    (and suffix (= suffix (str (parse-uuid suffix)))
         (Files/isRegularFile file (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
         (not (.isPresent (ProcessHandle/of (long (parse-long worker))))))))

(defn- ^{:stratum 0} unavailable []
  (anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/kubectl-unavailable
                       (msg/t :anomalies.agent-environment-kubernetes/kubectl-unavailable) {}))

(defn- ^{:stratum 0} allocate! [^Path directory]
  (let [worker (.pid (ProcessHandle/current))
        name (str "mfs-transport-" worker "-" (random-uuid) ".json")
        mode (PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]
    (Files/createFile (.resolve directory name) (into-array FileAttribute [mode]))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} prepare!
  "Call on worker startup and before staging. Leave live and reused PIDs alone.
   A private runtime directory must never be shared across machines or PID namespaces."
  [directory]
  (try+
    (when (private? directory)
      (with-open [files (Files/newDirectoryStream directory "mfs-transport-*.json")]
        (doseq [file files :when (orphan? file)] (Files/deleteIfExists file)))
      directory)
    (catch IOException _ nil)
    (catch SecurityException _ nil)
    ;; DirectoryIteratorException wraps the failure from advancing the stream.
    ;; Babashka does not expose that class directly.
    (catch RuntimeException e (when-not (instance? IOException (ex-cause e)) (throw e)))))

(defn- ^{:stratum 1} invoke-staged! [file body invoke!]
  (let [result (volatile! nil)]
    (cleanup/finish!
     #(let [written (try+
                      (Files/write file ^bytes body (into-array OpenOption [StandardOpenOption/WRITE LinkOption/NOFOLLOW_LINKS]))
                      (catch IOException _ nil))]
        (vreset! result (if written (invoke! file) (unavailable))))
     #(Files/deleteIfExists file))
    @result))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invoke!
  "Never translate a runner or cleanup exception to proof of non-submission."
  [directory body invoke!]
  (let [file (try+
               (some-> (prepare! directory) allocate!)
               (catch IOException _ nil)
               (catch SecurityException _ nil))]
    (if file (invoke-staged! file body invoke!) (unavailable))))

(comment (prepare! nil))
