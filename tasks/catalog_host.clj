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
(ns catalog-host
  "The host sees only disposable inputs, the socket directory and bounded artifacts."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [catalog-container :as container]
            [clojure.string :as str]
            [oss-operations :as ops]
            [task-messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} tool-checkout
  "Sparse checkout populated by the credentialed action before the project is present."
  "../lint/clojure/src")

(def ^{:stratum 0} output
  "The artifact uploader reads only this fresh host directory."
  "../implementation")

(def ^{:stratum 0} bundle
  "Only a prepared worker exports a Git bundle alongside its receipt."
  "change.bundle")

(defn ^{:stratum 0} require! [ok stage]
  (when-not ok
    (throw (ex-info (msg/t :catalog/isolation-failed {:stage stage}) {:stage stage}))))

(defn ^{:stratum 0} initialize! [{:keys [job passwd policy uid]}]
  (let [home (fs/path job container/home-name)
        owner-only "rwx------"]
    (fs/create-dirs home)
    (doseq [dir [job home]] (fs/set-posix-file-permissions dir owner-only))
    (p/shell "cp" "-a" "." (container/path job container/source-name))
    (spit (str passwd) (container/accounts policy uid))))

(defn ^{:stratum 0} worker! [settings task & args]
  (apply p/shell (container/worker settings task args)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} runner-paths [settings uid temp]
  (let [root (fs/path temp (:catalog/workspace settings))
        job (fs/path root "job")
        passwd (fs/path root "passwd")
        user (str uid ":" uid)
        jdk (System/getenv "JAVA_HOME")
        cli (-> (fs/which "clojure") fs/canonicalize fs/parent fs/parent str)]
    (require! (str/ends-with? cli "/ClojureTools") :clojure)
    (require! (and jdk (str/starts-with? jdk "/opt/hostedtoolcache/Java_")) :jdk)
    {:policy settings
     :job job
     :passwd passwd
     :uid uid
     :user user
     :jdk jdk
     :cli cli}))

(defn ^{:stratum 1} export! [{:keys [policy job]} destination]
  (let [limit (:catalog/artifact-limit-bytes policy)
        no-links {:nofollow-links true}]
    (fs/create-dir destination)
    (doseq [name [container/result-name bundle]
            :let [file (fs/path job name)]
            :when (or (= name container/result-name) (fs/exists? file no-links))]
      (require! (and (fs/regular-file? file no-links) (<= (fs/size file) limit)) :artifact)
      (fs/copy file (fs/path destination name)))))

(defn ^{:stratum 1} wait-for-socket! [socket {:catalog/keys [startup-attempts poll-interval-ms]}]
  (loop [remaining startup-attempts]
    (when-not (fs/exists? socket {:nofollow-links true})
      (require! (pos? remaining) :startup)
      (Thread/sleep poll-interval-ms)
      (recur (dec remaining)))))

(defn ^{:stratum 1} start! [settings]
  (let [command (container/inspector settings)
        id (str/trim (:out (apply p/shell {:out :string} command)))]
    (require! (re-matches #"[0-9a-f]{64}" id) :container-id)
    id))

(defn ^{:stratum 1} prepare! [{:keys [policy] :as settings}]
  (doseq [task (:catalog/prepare policy)] (worker! settings task)))

(defn ^{:stratum 1} signed-worker! [{:keys [job] :as settings} task & args]
  (ops/issue-key! job)
  (try
    (apply worker! settings task args)
    (finally (fs/delete-if-exists (ops/signing-key job)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute! [{:keys [policy job] :as settings}]
  (let [request-dir "../request"]
    (fs/copy (fs/path request-dir container/request-name) (fs/path job container/request-name))
    (signed-worker! (assoc settings :execute? true) (:catalog/worker policy))))

(defn ^{:stratum 2} paths [settings]
  (let [temp (System/getenv "RUNNER_TEMP")
        uid (str/trim (:out (p/shell {:out :string} "id" "-u")))]
    (require! (re-matches #"[1-9][0-9]*" uid) :nonroot)
    (require! (and temp (fs/absolute? temp)) :runner-temp)
    (runner-paths settings uid temp)))

(defn ^{:stratum 2} with-inspector! [{:keys [policy job] :as settings} operation]
  (let [tool (fs/canonicalize tool-checkout)
        ipc (fs/path (fs/parent job) "ipc")
        socket (fs/path ipc (fs/file-name (:catalog/socket policy)))
        isolated (assoc settings :ipc ipc :tool tool)]
    (require! (fs/regular-file? (fs/path tool "stratum_lint" "interface.clj")) :private-tool)
    (fs/create-dir ipc)
    (try
      (let [id (start! isolated)]
        (try
          (wait-for-socket! socket policy)
          (operation isolated)
          (finally (p/shell "docker" "rm" "--force" id))))
      (finally
        (fs/delete-if-exists socket)
        (fs/delete ipc)))))

(defn ^{:stratum 2} verify! [{:keys [job] :as settings}]
  (export! settings output)
  (p/shell "bb" "catalog:verify-worker" (container/path output container/result-name)
           (container/path output bundle) (ops/trusted-signers job)))
