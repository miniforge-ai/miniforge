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
(ns ai.miniforge.cli.catalog.publication-test
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.test :refer [deftest is]]
            [clojure.string :as str]
            [ai.miniforge.redaction.interface :as redaction]
            [ai.miniforge.cli.catalog.publication :as publication]
            [ai.miniforge.cli.catalog.state :as state]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} fixture! [mutate?]
  (let [root (str (fs/create-temp-dir {:prefix "catalog-hook-fixture-"}))
        hook (str (fs/path root ".githooks/pre-commit"))]
    (state/execute! root "git" "init" "-b" "main")
    (doseq [[key value] {"user.name" "Fixture" "user.email" "fixture@miniforge.ai" "commit.gpgsign" "false"}]
      (state/execute! root "git" "config" key value))
    (spit (str (fs/path root "feature.txt")) "baseline")
    (state/execute! root "git" "add" ".")
    (state/execute! root "git" "commit" "-m" "Baseline")
    (let [baseline (state/execute! root "git" "rev-parse" "HEAD")]
      (spit (str (fs/path root "feature.txt")) "candidate")
      (state/execute! root "git" "add" ".")
      (state/execute! root "git" "commit" "-m" "Checkpoint")
      (fs/create-dirs (fs/parent hook))
      (state/execute! root "git" "config" "core.hooksPath" "/dev/null")
      (spit hook (str "#!/usr/bin/env bb\n(spit \"hook-ran\" \"yes\")\n"
                      "(spit \"hook-env\" (pr-str (select-keys (System/getenv) [\"GH_TOKEN\" \"OPENROUTER_API_KEY\" \"GITHUB_OUTPUT\"])))\n"
                      (when mutate? "(spit \"feature.txt\" \"unreviewed\") (require '[babashka.process :as p]) (p/shell \"git\" \"add\" \"feature.txt\")\n")))
      (.setExecutable (java.io.File. hook) true)
      {:root root :baseline baseline :prepared {:commit-sha (state/execute! root "git" "rev-parse" "HEAD")
                                                :release-meta {:release/commit-message "Publish reviewed change"}}})))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} source-verification-checks-every-fetch-and-push-destination
  (let [{:keys [root]} (fixture! false)
        target "https://github.com/miniforge-ai/miniforge.git"]
    (try
      (state/execute! root "git" "remote" "add" "origin" target)
      (is (nil? (state/verify-source! root (state/configuration))))
      (state/execute! root "git" "remote" "set-url" "--push" "origin" target)
      (state/execute! root "git" "remote" "set-url" "--add" "--push" "origin" "https://github.com/other/repository.git")
      (is (thrown? Exception (state/verify-source! root (state/configuration))))
      (state/execute! root "git" "remote" "set-url" "origin" "https://github.com/another/repository.git")
      (is (thrown? Exception (state/verify-source! root (state/configuration))))
      (finally (fs/delete-tree root)))))

(deftest ^{:stratum 1} git-effects-ignore-another-repositorys-hook-environment
  (let [own (fixture! false)
        foreign (fixture! false)
        foreign-head (state/execute! (:root foreign) "git" "rev-parse" "HEAD")]
    (try
      (binding [process/*defaults* (update process/*defaults* :extra-env merge
                                           {"GIT_DIR" (str (fs/path (:root foreign) ".git"))
                                            "GIT_WORK_TREE" (:root foreign)
                                            "GIT_INDEX_FILE" (str (fs/path (:root foreign) ".git/index"))})]
        (is (= (str (fs/canonicalize (:root own))) (state/execute! (:root own) "git" "rev-parse" "--show-toplevel")))
        (state/execute! (:root own) "git" "reset" "--soft" (:baseline own))
        (is (= foreign-head (state/execute! (:root foreign) "git" "rev-parse" "HEAD")))
        (is (= (:baseline own) (state/execute! (:root own) "git" "rev-parse" "HEAD"))))
      (finally (fs/delete-tree (:root own)) (fs/delete-tree (:root foreign))))))

(deftest ^{:stratum 1} publication-runs-hooks-and-rejects-any-unreviewed-tree-change
  (doseq [mutate? [false true]]
    (let [{:keys [root baseline prepared]} (fixture! mutate?)]
      (try
        (let [prepared (assoc-in prepared [:release-meta :release/commit-message] "Publish catalog-fixture-secret")
              committed (with-redefs [redaction/redact #(str/replace % "catalog-fixture-secret" "[REDACTED]")]
                          (binding [process/*defaults* (update process/*defaults* :extra-env merge
                                                               {"GH_TOKEN" "fixture-token" "OPENROUTER_API_KEY" "fixture-key"
                                                                "GITHUB_OUTPUT" "fixture-output"})]
                            (publication/commit-reviewed-tree! root baseline prepared)))]
          (is (fs/exists? (fs/path root "hook-ran")))
          (is (= "{}" (slurp (str (fs/path root "hook-env")))))
          (is (= mutate? (nil? committed)))
          (is (= "Publish [REDACTED]" (state/execute! root "git" "log" "-1" "--format=%s")))
          (is (= baseline (state/execute! root "git" "rev-parse" "HEAD^"))))
        (finally (fs/delete-tree root))))))
