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
(ns preview
  "Hosted smoke test of the catalog worktree and signed bundle, without model credentials."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [catalog-container :as container]
            [catalog-host :as host]
            [catalog-policy :as policy]
            [cheshire.core :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [oss-operations :as ops]
            [stratum.policy :as lint]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} fixture
  "Keep the sample change and independent credential assertions together."
  (delay (edn/read-string (slurp (io/resource "preview-fixture.edn")))))

(def ^{:stratum 0} harness
  "Keep the same relative source checkout on the runner and in its disposable copy."
  "preview/verification")

(defn ^{:stratum 0} capture [& args]
  (str/trim (:out (apply p/shell {:out :string} args))))

(defn ^{:stratum 0} result [sha]
  {:preview_only true
   :status "prepared"
   :prepared {:commit-sha sha}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-fixture! [{:keys [policy] :as settings}]
  (let [tasks (container/path (:catalog/job policy) harness "bb.edn")]
    (host/signed-worker! settings "--config" tasks "sign")))

(defn ^{:stratum 1} assert-private! []
  (let [{:keys [forbidden-env unmounted]} @fixture
        tool (:catalog/tool (policy/load-policy policy/resource))
        private-paths (conj unmounted tool)]
    (assert (every? nil? (map #(System/getenv %) forbidden-env)))
    (assert (not-any? fs/exists? private-paths))
    (assert (= lint/socket-env (System/getenv "MINIFORGE_AGENT_ENV_ALLOW")))
    (assert (fs/exists? (System/getenv lint/socket-env)))))

(defn ^{:stratum 1} inspect! []
  (let [settings (policy/load-policy policy/resource)
        job (:job (host/paths settings))
        ancestor (str "ancestor=" (:catalog/image settings))]
    (doseq [file [container/result-name host/bundle]
            :let [export (container/path host/output file)]]
      (assert (pos? (fs/size export)))
      (p/shell "cmp" export (container/path job file)))
    (assert (not (fs/exists? (fs/path (fs/parent job) "ipc"))))
    (assert (empty? (capture "docker" "ps" "--quiet" "--filter" ancestor)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} exercise! []
  (let [{:keys [job] :as settings} (host/paths (policy/load-policy policy/resource))
        source (fs/path ".." harness)
        target (fs/path job harness)]
    (fs/create-dirs (fs/parent target))
    (fs/copy-tree source target)
    (host/with-inspector! settings run-fixture!)))

(defn ^{:stratum 2} sign! []
  (let [job (System/getenv "RUNNER_TEMP")
        source (container/path job container/source-name)
        before (capture "git" "rev-parse" "HEAD")
        bundle (container/path job host/bundle)
        receipt (container/path job container/result-name)
        {:keys [edit file message checks verification bricks]} @fixture]
    (assert-private!)
    (assert (fs/regular-file? (ops/signing-key job)))
    (let [socket (ops/configure! ["--source" source "--worker"])]
      (assert-private!)
      (assert (not (fs/exists? (ops/signing-key job))))
      ;; Verify the tool survived the container change after the key file is gone.
      (p/shell "locale" "charmap")
      (p/shell "rg" "--version")
      (p/shell "git" "--version")
      (apply p/shell (conj verification (container/path job harness checks)))
      (apply p/shell bricks)
      (doseq [tool ["gh" "opencode"]] (p/shell tool "--version"))
      (p/shell "clojure" "-Sdescribe")
      (spit file edit :append true)
      (p/shell "git" "add" "--" file)
      (p/shell {:extra-env {"SSH_AUTH_SOCK" socket}}
               "git" "-c" "core.hooksPath=.githooks" "commit" "-S" "-m" message))
    (assert (= before (capture "git" "rev-parse" "HEAD^")))
    (p/shell "git" "bundle" "create" bundle "HEAD" (str "^" before))
    (p/shell "git" "bundle" "verify" bundle)
    (spit receipt (json/generate-string (result (capture "git" "rev-parse" "HEAD"))))
    ;; Host verification must succeed even when no worker task or worker trust store survives.
    (fs/move "bb.edn" (fs/path job "retired.edn"))
    (spit (str (ops/signing-key job) ".allowed") "")))
