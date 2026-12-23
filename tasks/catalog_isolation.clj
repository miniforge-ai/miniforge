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
(ns catalog-isolation
  "Ubuntu Actions host. Only disposable copies cross into the factory."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [catalog-lint :as lint]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} image
  "docker.io/library/node@sha256:43ec2f95b8038531965a53e6f0ac513eaf732ca2e94684e3f68f8720884201a7")

(def ^{:stratum 0} model-env
  ["GH_TOKEN" "OPENROUTER_API_KEY" "MINIFORGE_LLM_MODEL" "OSS_RETRY_ID" "OSS_RETRY_PROPOSAL"])

(defn ^{:stratum 0} mount [source target writable?]
  ["--mount" (str "type=bind,src=" source ",dst=" target (when-not writable? ",readonly"))])

(defn ^{:stratum 0} paths []
  (let [root (fs/path (System/getenv "RUNNER_TEMP") "catalog-isolation")]
    {:job (fs/path root "job") :bridge (fs/path root "bridge")
     :uid (str/trim (:out (p/shell {:out :string} "id" "-u")))
     :jdk (System/getenv "JAVA_HOME")
     :cli (-> (fs/which "clojure") fs/canonicalize fs/parent fs/parent str)}))

(defn ^{:stratum 0} accounts [uid]
  ;; Checkpoint protection checks ancestor ownership by name. Retain the
  ;; identity of / and /tmp without importing any runner accounts.
  (lint/check! (re-matches #"[1-9][0-9]*" uid))
  (str "root:!:0:0:root:/root:/usr/sbin/nologin\n"
       "worker:x:" uid ":" uid ":factory:/job/home:/bin/sh\n"))

(defn ^{:stratum 0} export! [job output]
  ;; Containers have exited. Accept direct regular files only, never a worker
  ;; directory or a link that the host artifact uploader could follow.
  (fs/create-dir output)
  (doseq [name ["result.json" "change.bundle"]
          :let [file (fs/path job name)]
          :when (or (= name "result.json") (fs/exists? file {:nofollow-links true}))]
    (lint/check! (and (fs/regular-file? file {:nofollow-links true}) (<= (fs/size file) 10485760)))
    (fs/copy file (fs/path output name))))

(defn ^{:stratum 0} wait-for-socket! [socket]
  (loop [remaining 200]
    (when-not (fs/exists? socket {:nofollow-links true})
      (lint/check! (pos? remaining))
      (Thread/sleep 100)
      (recur (dec remaining)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} initialize! [{:keys [job bridge uid]}]
  (fs/create-dirs (fs/path job "home"))
  (doseq [dir [job (fs/path job "home")]] (fs/set-posix-file-permissions dir "rwx------"))
  (fs/create-dirs bridge)
  (p/shell "cp" "-a" "." (str (fs/path job "source")))
  (fs/copy "tasks/catalog_lint.clj" bridge)
  (spit (str (fs/path bridge "passwd")) (accounts uid))
  ;; The frozen checkout uses bb -Sdeps for lint in both its gate and hooks.
  ;; Route that exact command through the client. All other bb calls stay native.
  (let [shim (str (fs/path bridge "bb"))]
    (spit shim (str "#!/bin/sh\n"
                    "if [ \"$1\" = -Sdeps ] && [ \"$4\" = stratum-lint.interface ]; then\n"
                    "  exec /usr/local/bin/bb -cp /bridge -m catalog-lint \"$@\"\n"
                    "fi\nexec /usr/local/bin/bb \"$@\"\n"))
    (fs/set-posix-file-permissions shim "r-xr-xr-x")))

(defn ^{:stratum 1} inspector [{:keys [bridge uid]} tool]
  ;; The host never parses worker messages or reads the linter's scratch files.
  (lint/check! (re-matches #"[1-9][0-9]*" uid))
  (concat ["docker" "run" "--detach" "--init" "--network=none" "--read-only"
           "--cap-drop=ALL" "--security-opt=no-new-privileges" "--log-driver=none"
           "--pids-limit=96" "--memory=768m" "--cpus=1" "--user" (str uid ":" uid)
           "--tmpfs" "/tmp:rw,noexec,nosuid,nodev,size=128m,mode=1777" "--workdir" "/tmp"
           "-e" "HOME=/tmp" "--entrypoint" "/usr/local/bin/bb"]
          (mount (fs/canonicalize (fs/which "bb")) "/usr/local/bin/bb" false)
          (mount (fs/path bridge "catalog_lint.clj") "/client/catalog_lint.clj" false)
          (mount tool "/tool" false)
          (mount (fs/path bridge "ipc") "/ipc" true)
          [image "-cp" "/client" "-e"
           "(require 'catalog-lint) (catalog-lint/serve! \"/ipc/lint.sock\" \"/tool\" (fn [] @(promise)))"]))

(defn ^{:stratum 1} container [{:keys [job bridge uid cli jdk]} task args]
  (lint/check! (and (re-matches #"[1-9][0-9]*" uid) (str/ends-with? cli "/ClojureTools")
                    (str/starts-with? jdk "/opt/hostedtoolcache/Java_")))
  (concat ["docker" "run" "--rm" "--init" "--cap-drop=ALL" "--security-opt=no-new-privileges"
           "--user" (str uid ":" uid) "--workdir" "/job/source"
           "-e" "HOME=/job/home" "-e" "NPM_CONFIG_PREFIX=/job/home/npm" "-e" "JAVA_HOME=/jdk"
           "-e" "JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStore=/trust/cacerts"
           "-e" "RUNNER_TEMP=/job" "-e" "GITHUB_ENV=/job/env" "-e" "MINIFORGE_HOME=/job/home/miniforge"
           "-e" "MINIFORGE_LLM_BACKEND=opencode"
           "-e" (str "PATH=/bridge:/job/home/npm/bin:/jdk/bin:" cli "/bin:/usr/local/bin:/usr/bin:/bin")]
          (mount job "/job" true)
          (mount bridge "/bridge" false)
          (mount (fs/path bridge "passwd") "/etc/passwd" false)
          (mount cli cli false)
          (mount jdk "/jdk" false)
          ;; Hosted Java may link outside JAVA_HOME. Resolve on the runner and
          ;; share just the public trust store, never the runner's /etc tree.
          (mount (fs/canonicalize (fs/path jdk "lib" "security" "cacerts")) "/trust/cacerts" false)
          (mapcat #(mount (fs/canonicalize (fs/which %)) (str "/usr/local/bin/" %) false)
                  ["bb" "clj-kondo" "gh"])
          (when (= "catalog:worker" task) (mapcat #(vector "-e" %) model-env))
          [image "bb" task] args))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} isolated! [[mode task & args]]
  (let [{:keys [job bridge] :as settings} (paths)
        tool (str (fs/canonicalize "../lint/clojure/src"))
        ipc (fs/path bridge "ipc")
        socket (fs/path ipc "lint.sock")
        marker (str (random-uuid))]
    (lint/check! (fs/regular-file? (fs/path tool "stratum_lint" "interface.clj")))
    (when (= mode "prepare") (initialize! settings))
    (println (str "::stop-commands::" marker))
    (flush)
    (try
      (if (= mode "verify")
        (do (apply p/shell (container settings task args))
            (export! job "../implementation"))
        (let [_ (fs/create-dir ipc)
              id (str/trim (:out (apply p/shell {:out :string} (inspector settings tool))))]
          (lint/check! (re-matches #"[0-9a-f]{64}" id))
          (try
            (wait-for-socket! socket)
            (case mode
              "prepare" (doseq [t ["catalog:setup-factory" "test:stratum-lint-files" "poly:check"]]
                          (apply p/shell (container settings t [])))
              "execute" (do (fs/copy "../request/request.json" (fs/path job "request.json"))
                            (apply p/shell (container settings task args))))
            (finally
              (p/shell "docker" "rm" "--force" id)
              (fs/delete-if-exists socket)
              (fs/delete ipc)))))
      (finally
        (println (str "::" marker "::"))))))
