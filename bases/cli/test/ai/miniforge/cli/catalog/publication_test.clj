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
            [clojure.test :refer [deftest is]]
            [clojure.string :as str]
            [ai.miniforge.redaction.interface :as redaction]
            [ai.miniforge.cli.catalog.factory :as factory]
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
                      (when mutate? "(spit \"feature.txt\" \"unreviewed\") (require '[babashka.process :as p]) (p/shell \"git\" \"add\" \"feature.txt\")\n")))
      (.setExecutable (java.io.File. hook) true)
      {:root root :baseline baseline :prepared {:commit-sha (state/execute! root "git" "rev-parse" "HEAD")
                                               :release-meta {:release/commit-message "Publish reviewed change"}}})))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} publication-runs-hooks-and-rejects-any-unreviewed-tree-change
  (doseq [mutate? [false true]]
    (let [{:keys [root baseline prepared]} (fixture! mutate?)]
      (try
        (let [prepared (assoc-in prepared [:release-meta :release/commit-message] "Publish catalog-fixture-secret")
              committed (with-redefs [redaction/redact #(str/replace % "catalog-fixture-secret" "[REDACTED]")]
                          (factory/commit-reviewed-tree! root baseline prepared))]
          (is (fs/exists? (fs/path root "hook-ran")))
          (is (= mutate? (nil? committed)))
          (is (= "Publish [REDACTED]" (state/execute! root "git" "log" "-1" "--format=%s")))
          (is (= baseline (state/execute! root "git" "rev-parse" "HEAD^"))))
        (finally (fs/delete-tree root))))))
