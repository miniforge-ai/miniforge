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
(ns catalog-container
  "Translate the validated policy and runner paths to OCI arguments."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [stratum.policy :as lint]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} model-env
  "Only the execute step may inherit these values. Pass names so credentials stay out of argv."
  ["GH_TOKEN" "OPENROUTER_API_KEY" "MINIFORGE_LLM_MODEL" "OSS_RETRY_ID" "OSS_RETRY_PROPOSAL"])

(def ^{:stratum 0} unprivileged
  "Both roles drop every capability and prohibit privilege escalation regardless of tuning."
  ["docker" "run" "--init" "--cap-drop=ALL" "--security-opt=no-new-privileges"])

(def ^{:stratum 0} offline
  "The private parser may write only to scratch and IPC. Its output cannot reach Actions logs."
  ["--detach" "--network=none" "--read-only" "--log-driver=none"])

(def ^{:stratum 0} source-name
  "The factory checkout must keep its name across host copy and worker startup."
  "source")

(def ^{:stratum 0} home-name
  "Keep account lookup and HOME aligned inside the disposable job."
  "home")

(def ^{:stratum 0} result-name
  "Required worker receipt for verification and export."
  "result.json")

(def ^{:stratum 0} request-name
  "The artifact download and the isolated CLI share one request basename."
  "request.json")

(def ^{:stratum 0} runner-tools
  "Limit executable mounts to Babashka for tasks, the native linter and the GitHub client."
  ["bb" "clj-kondo" "gh"])

(def ^{:stratum 0} passwd-file
  "Use the system lookup path so Java can resolve owners without exposing host accounts."
  "/etc/passwd")

(defn ^{:stratum 0} path [root & segments]
  (str (apply fs/path root segments)))

(defn- ^{:stratum 0} mount [source target writable?]
  (let [options ["type=bind" (str "src=" source) (str "dst=" target)]
        fields (cond-> options (not writable?) (conj "readonly"))]
    ["--mount" (str/join "," fields)]))

(defn- ^{:stratum 0} environment [[key value]]
  ["--env" (str key "=" value)])

(defn- ^{:stratum 0} resources [{:keys [pids memory-mib cpus scratch-mib]}]
  ;; Babashka uses the platform temp directory, which must be writable by the nonroot UID.
  (let [temp "/tmp"
        scratch (str temp ":rw,noexec,nosuid,nodev,size=" scratch-mib "m,mode=1777")]
    ["--pids-limit" (str pids) "--memory" (str memory-mib "m") "--cpus" (str cpus)
     "--tmpfs" scratch "--workdir" temp "--env" (str "HOME=" temp)]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} accounts [{:catalog/keys [job root-account worker-shell]} uid]
  ;; Java checks the owner of / and /tmp by name. Never import runner accounts.
  (let [home (path job home-name)
        worker ["worker" "x" uid uid "factory" home worker-shell]]
    (str (str/join ":" root-account) "\n" (str/join ":" worker) "\n")))

(defn- ^{:stratum 1} worker-settings [{:catalog/keys [job binaries worker-path worker-env jdk trust-store]} cli]
  (let [home (path job home-name)
        npm (path home "npm")
        search [binaries (path jdk "bin") (path cli "bin") (path npm "bin")]
        java-options (str "-Djavax.net.ssl.trustStore=" trust-store)]
    (assoc worker-env
           "HOME" home
           "NPM_CONFIG_PREFIX" npm
           "JAVA_HOME" jdk
           "JAVA_TOOL_OPTIONS" java-options
           "RUNNER_TEMP" job
           "MINIFORGE_HOME" (path home "miniforge")
           "PATH" (str/join ":" (into search worker-path)))))

(defn- ^{:stratum 1} binary [directory tool]
  (mount (fs/canonicalize (fs/which tool)) (path directory tool) false))

(defn ^{:stratum 1} inspector [{:keys [policy user ipc tool]}]
  (let [{:catalog/keys [image inspector binaries socket]} policy
        entry (path binaries "bb")
        task (str "/" lint/task-file)
        source (fs/canonicalize (fs/parent lint/task-file))
        classpath (str (fs/parent (fs/parent task)) ":" (:catalog/tool policy))]
    (concat unprivileged offline (resources inspector)
            ["--user" user "--entrypoint" entry]
            (mount (fs/canonicalize (fs/which "bb")) entry false)
            (mount source (fs/parent task) false)
            (mount tool (:catalog/tool policy) false)
            (mount ipc (fs/parent socket) true)
            [image "--config" task "-cp" classpath "serve" socket])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} worker [{:keys [policy user ipc cli jdk job passwd execute?]} task args]
  (let [{:catalog/keys [image binaries socket trust-store]} policy
        destination (:catalog/job policy)
        working (path destination source-name)
        cacerts (fs/canonicalize (fs/path jdk "lib" "security" "cacerts"))
        ;; Keep the isolated client in the agent's own tool calls. Never forward the signing socket.
        env (assoc (worker-settings policy cli) lint/socket-env socket "MINIFORGE_AGENT_ENV_ALLOW" lint/socket-env)]
    (concat unprivileged ["--rm" "--user" user "--workdir" working]
            (mapcat environment env)
            (mount job destination true)
            (mount passwd passwd-file false)
            (mount cli cli false)
            (mount jdk (:catalog/jdk policy) false)
            (mount cacerts trust-store false)
            (mapcat (partial binary binaries) runner-tools)
            (mount ipc (fs/parent socket) false)
            (when execute? (mapcat #(vector "--env" %) model-env))
            [image "bb" task] args)))
