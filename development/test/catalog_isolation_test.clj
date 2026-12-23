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
(ns catalog-isolation-test
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [catalog-isolation :as isolation]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} resolve-system-ancestors-and-nonroot-worker
  (is (= ["root:!:0:0:root:/root:/usr/sbin/nologin"
          "worker:x:1001:1001:factory:/job/home:/bin/sh"]
         (str/split-lines (isolation/accounts "1001"))))
  (is (thrown? Exception (isolation/accounts "0"))))

(deftest ^{:stratum 0} only-worker-gets-model-and-read-token
  (let [config {:job "/scratch/job" :bridge "/scratch/bridge" :uid "1001"
                :cli "/tmp/usr/local/opt/ClojureTools" :jdk "/opt/hostedtoolcache/Java_Temurin/21"}
        args #(vec (isolation/container config % []))
        env-names #(set (for [[flag value] (partition 2 1 %) :when (and (= "-e" flag) (not (str/includes? value "=")))]
                          value))]
    (with-redefs [fs/which #(str "/bin/" %) fs/canonicalize identity]
      (doseq [task ["catalog:setup-factory" "test:stratum-lint-files" "poly:check" "catalog:worker" "catalog:verify-worker"]
              :let [cmd (args task)
                    mounts (filter #(str/starts-with? % "type=bind") cmd)]]
        (is (every? (set cmd) ["--cap-drop=ALL" "--security-opt=no-new-privileges" "1001:1001"]))
        (is (= ["type=bind,src=/scratch/job,dst=/job"] (remove #(str/ends-with? % ",readonly") mounts)))
        (is (= 9 (count mounts)))
        (is (some #{"JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStore=/trust/cacerts"} cmd))
        (is (some #{(str "type=bind,src=" (:jdk config) "/lib/security/cacerts,dst=/trust/cacerts,readonly")} mounts))
        (is (not-any? #(re-find #"docker\.sock|/lint|\.gitlibs|/home/runner" %) mounts))
        (is (= (if (= task "catalog:worker")
                 #{"GH_TOKEN" "OPENROUTER_API_KEY" "MINIFORGE_LLM_MODEL" "OSS_RETRY_ID" "OSS_RETRY_PROPOSAL"}
                 #{}) (env-names cmd)))))))

(deftest ^{:stratum 0} parser-has-only-the-tool-and-an-empty-socket-directory
  (with-redefs [fs/which #(str "/bin/" %) fs/canonicalize identity]
    (let [cmd (isolation/inspector {:bridge "/bridge" :uid "1001"} "/lint/src")]
      (is (every? (set cmd) ["--network=none" "--read-only" "--cap-drop=ALL" "--security-opt=no-new-privileges"
                             "--pids-limit=96" "--memory=768m" "--cpus=1" "1001:1001"]))
      (is (= ["HOME=/tmp"] (for [[flag value] (partition 2 1 (take-while #(not= isolation/image %) cmd))
                                 :when (#{"-e" "--env" "--env-file"} flag)] value)))
      (is (= ["type=bind,src=/bin/bb,dst=/usr/local/bin/bb,readonly"
              "type=bind,src=/bridge/catalog_lint.clj,dst=/client/catalog_lint.clj,readonly"
              "type=bind,src=/lint/src,dst=/tool,readonly"
              "type=bind,src=/bridge/ipc,dst=/ipc"]
             (filter #(str/starts-with? % "type=bind") cmd)))
      (is (thrown? Exception (isolation/inspector {:uid "0"} "/lint/src"))))))

(deftest ^{:stratum 0} inspector-removed-on-startup-and-worker-failure
  (fs/with-temp-dir [bridge {:prefix "sidecar-"}]
    (doseq [failure [:startup :worker]]
      (let [calls (atom [])
            id (apply str (repeat 64 "d"))]
        (with-redefs [fs/which (constantly "/bin/bb") fs/canonicalize identity fs/regular-file? (constantly true)
                      isolation/paths (constantly {:bridge bridge :uid "1001"})
                      isolation/initialize! (constantly nil)
                      isolation/wait-for-socket! (fn [_] (when (= failure :startup)
                                                           (throw (ex-info "startup" {}))))
                      isolation/container (fn [& _] (throw (ex-info "worker" {})))
                      p/shell (fn [& args] (swap! calls conj args) {:out (str id "\n")})]
          (is (thrown-with-msg? Exception (re-pattern (name failure)) (isolation/isolated! ["prepare"]))))
        (is (= 2 (count @calls)))
        (is (= ["docker" "rm" "--force" id] (last @calls)))
        (is (not (fs/exists? (fs/path bridge "ipc"))))))))

(deftest ^{:stratum 0} artifact-export-rejects-worker-links
  (fs/with-temp-dir [root {}]
    (let [job (fs/create-dir (fs/path root "job"))
          private (fs/path root "hidden")
          result (fs/path job "result.json")]
      (spit (str private) "never export")
      (fs/create-sym-link result private)
      (is (thrown? Exception (isolation/export! job (fs/path root "bad"))))
      (is (not (fs/exists? (fs/path root "bad/result.json"))))
      (fs/delete result)
      (spit (str result) "{}")
      (fs/create-sym-link (fs/path job "change.bundle") private)
      (is (thrown? Exception (isolation/export! job (fs/path root "also-bad"))))
      (is (not (fs/exists? (fs/path root "also-bad/change.bundle"))))
      (is (= "{}" (slurp (str (fs/path root "also-bad/result.json"))))))))
