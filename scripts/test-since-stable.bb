#!/usr/bin/env bb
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

(require '[babashka.process :as p]
         '[clojure.string :as str]
         '[ai.miniforge.anomaly.interface :as anomaly]
         '[ai.miniforge.bb-test-runner.interface :as bb-test-runner])

(def ^:private clean-env
  (bb-test-runner/sanitize-git-worktree-env (into {} (System/getenv))))

(defn- sh-string
  [argv]
  (let [{:keys [exit out err]} (apply p/sh (concat [{:out :string
                                                     :err :string
                                                     :env clean-env}]
                                                   argv))]
    (when-not (zero? exit)
      (binding [*out* *err*]
        (when-not (str/blank? err)
          (println err)))
      (throw (ex-info "Command failed."
                      {:argv argv
                       :exit exit
                       :err err})))
    out))

(defn- run-step!
  [{:keys [label argv]}]
  (println (str "▶ " label))
  (let [proc (apply p/process (concat [{:out :inherit
                                        :err :inherit
                                        :env clean-env}]
                                      argv))
        heartbeat-ms (* 1000 (bb-test-runner/heartbeat-seconds clean-env))]
    (loop [elapsed heartbeat-ms]
      (let [result (deref proc heartbeat-ms ::timeout)]
        (if (= ::timeout result)
          (do
            (println (str "  Stable-derived tests still running... "
                          (quot elapsed 1000)
                          "s elapsed"))
            (recur (+ elapsed heartbeat-ms)))
          (:exit result))))))

(defn- parse-error?
  [value]
  (false? (:ok? value)))

(defn- print-parse-error!
  [result]
  (let [{:keys [code message data]} (:error result)]
    (binding [*out* *err*]
      (println (str "Stable-derived test input failed: " (name code)))
      (println message)
      (when (seq data)
        (println (pr-str data))))))

(defn- exit-on-parse-error!
  [result]
  (when (parse-error? result)
    (print-parse-error! result)
    (System/exit 2))
  result)

(def ^:private repo-root
  "The workspace root. `bb test` runs from it."
  ".")

(def ^:private known-untested-bricks
  "Bricks with tests that no project under projects/ tests: no project
   contains them, or their deps.edn does not declare their test
   directory. Neither `bb test` nor `poly test :all` runs their tests.
   Each needs a project that tests it, or a decision that it should have
   none; the PR doc
   docs/pull-requests/2026-12-06-claude-test-registration-1796543697.md
   records the gap. Remove an entry once a project tests it; the check
   fails while a listed brick is tested. Never add a brick here to pass
   the check."
  ["bases/cli"
   "bases/lsp-mcp-bridge"
   "bases/mcp-context-server"
   "components/adapter-miniforge"
   "components/buzzword-bingo"
   "components/datalevin"
   "components/dataset"
   "components/dataset-schema"
   "components/gate-classification"
   "components/metric-registry"
   "components/pipeline-pack"
   "components/pipeline-pack-store"
   "components/policy-calibration"
   "components/pr-scoring"
   "components/release-executor"
   "components/workflow-security-compliance"])

(def ^:private known-untested-location
  "Where `known-untested-bricks` lives, for the stale-entry hint."
  {:list "known-untested-bricks"
   :file "scripts/test-since-stable.bb"})

(defn- exit-on-untested-bricks!
  "Exit 1 when a brick with tests is in no project that tests it and is
   not in `known-untested-bricks`, when a listed brick no longer is, or
   when the workspace's config cannot be read for the check. Without
   this the plan below passes without running those tests."
  []
  (let [tested (bb-test-runner/workspace-tested-bricks repo-root)
        {:keys [unlisted stale]} (when-not (anomaly/anomaly? tested)
                                   (bb-test-runner/untested-brick-findings
                                    (bb-test-runner/bricks-with-tests repo-root)
                                    tested
                                    known-untested-bricks))]
    (binding [*out* *err*]
      (when (anomaly/anomaly? tested)
        (println (:anomaly/message tested)))
      (when (seq unlisted)
        (println (bb-test-runner/untested-bricks-report unlisted)))
      (when (seq stale)
        (println (bb-test-runner/stale-known-untested-report
                  stale known-untested-location))))
    (when (or (anomaly/anomaly? tested) (seq unlisted) (seq stale))
      (System/exit 1))))

(defn- stable-tags
  []
  (->> (sh-string (concat ["git" "tag" "-l"]
                          (bb-test-runner/stable-tag-globs)))
       str/split-lines
       (map str/trim)
       (remove str/blank?)
       vec))

(defn- changed-projects-since-stable
  []
  (-> (sh-string (bb-test-runner/changed-projects-since-stable-command))
      bb-test-runner/parse-project-list-output
      exit-on-parse-error!))

(defn- full-suite-step
  []
  {:label "No stable tag found locally; fetch tags or create a stable tag anchor to avoid a full Poly test sweep"
   :argv ["clojure" "-M:poly" "test"]})

(defn- effective-plan
  [parsed-args]
  (let [mode (or (:mode parsed-args) :subset)
        projects (or (seq (:projects parsed-args))
                     (seq (changed-projects-since-stable)))]
    (when (seq projects)
      (bb-test-runner/diagnostic-test-plan
       (assoc parsed-args
              :mode mode
              :projects (vec projects))))))

(defn -main
  [& args]
  (let [parsed-args (exit-on-parse-error!
                     (bb-test-runner/parse-diagnostic-args args))]
    (exit-on-untested-bricks!)
    (if-not (bb-test-runner/stable-tags-present? (stable-tags))
      (System/exit (run-step! (full-suite-step)))
      (if-let [plan (effective-plan parsed-args)]
        (do
          (println (:summary plan))
          (doseq [step (:steps plan)]
            (let [exit (run-step! step)]
              (when-not (zero? exit)
                (System/exit exit))))
          (println "✓ Stable-derived test plan passed"))
        (println "✓ No changed or affected projects since stable")))))

(apply -main *command-line-args*)
