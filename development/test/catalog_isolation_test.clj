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
            [catalog-isolation :as isolation]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} only-worker-gets-model-and-read-token
  (let [config {:job "/scratch/job" :bridge "/scratch/bridge" :uid "1001"
                :cli "/tmp/usr/local/opt/ClojureTools" :jdk "/opt/hostedtoolcache/Java_Temurin/21"}
        args #(vec (isolation/container config % []))
        env-names #(set (for [[flag value] (partition 2 1 %) :when (and (= "-e" flag) (not (str/includes? value "=")))]
                          value))]
    (with-redefs [fs/which #(str "/bin/" %) fs/canonicalize identity]
      (doseq [task ["catalog:setup-factory" "test:stratum-lint-files" "catalog:worker" "catalog:verify-worker"]
              :let [cmd (args task)
                    mounts (filter #(str/starts-with? % "type=bind") cmd)]]
        (is (every? (set cmd) ["--cap-drop=ALL" "--security-opt=no-new-privileges" "1001:1001"]))
        (is (= ["type=bind,src=/scratch/job,dst=/job"] (remove #(str/ends-with? % ",readonly") mounts)))
        (is (= 8 (count mounts)))
        (is (not-any? #(re-find #"docker\.sock|/lint|\.gitlibs|/home/runner" %) mounts))
        (is (= (if (= task "catalog:worker")
                 #{"GH_TOKEN" "OPENROUTER_API_KEY" "MINIFORGE_LLM_MODEL" "OSS_RETRY_ID" "OSS_RETRY_PROPOSAL"}
                 #{}) (env-names cmd)))))))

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
