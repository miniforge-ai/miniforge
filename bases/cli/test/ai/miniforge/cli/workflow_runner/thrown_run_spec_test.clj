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
(ns ai.miniforge.cli.workflow-runner.thrown-run-spec-test
  "A spec-driven run whose pipeline throws, through `run-workflow-from-spec!`:
   its work spec is filed under work/failed/, its manifest under the run's
   own checkpoint root follows it, and the caller gets the run's exception.
   An interrupted run is a cancellation, and its spec stays in
   work/in-progress/.

   Layer 0: with-work-spec
   Layer 1: tests"
  (:require
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.workflow-runner.spec-kanban :as kanban]
   [ai.miniforge.cli.workflow-runner.spec-run-harness :as harness]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} with-work-spec
  "Run `f` with the kanban folders under a temp dir holding one work spec;
   `f` gets the dir and the spec's path."
  [f]
  (fs/with-temp-dir [dir {:prefix "thrown-run-"}]
    (let [root (str dir)
          spec (str root "/work/thrown.spec.edn")
          prefix (str root "/work/")]
      (fs/create-dirs (fs/parent spec))
      (spit spec "{:spec/title \"t\"}")
      (with-redefs [kanban/work-dirs {:in-progress (str root "/work/in-progress")
                                      :done (str root "/work/done")
                                      :failed (str root "/work/failed")}
                    kanban/work-spec? (fn [provenance]
                                        (str/starts-with? (str (:source-file provenance)) prefix))]
        (f root spec)))))

(defn- ^{:stratum 0} run-spec-at!
  "`harness/run-spec!` with the real `start-spec!`, for the work spec at
   SPEC, with OPTS and OVERRIDES."
  [run-pipeline spec opts overrides]
  (harness/run-spec! run-pipeline
                     (merge {#'kanban/start-spec! kanban/start-spec!} overrides)
                     {:spec {:spec/title "t" :spec/workflow-type :quick-fix
                             :spec/provenance {:source-file spec}}
                      :opts opts}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-thrown-run-files-its-spec-and-rethrows-its-own-exception-test
  (testing "the pipeline wrote a manifest under the run's own root, then threw"
    (with-work-spec
      (fn [root spec]
        (fs/with-temp-dir [checkpoints {:prefix "thrown-run-root-"}]
          (let [boom (ex-info "pipeline exploded" {:cause :test})
                manifest (atom nil)
                run-pipeline (fn [_workflow _input opts]
                               (let [path (fs/path (:checkpoint/root opts)
                                                   (str (:workflow-id opts)) "manifest.edn")]
                                 (fs/create-dirs (fs/parent path))
                                 (spit (str path) (pr-str {:workflow/id (:workflow-id opts)
                                                           :workflow/spec-path "in-progress"
                                                           :workflow/spec-hash "h"}))
                                 (reset! manifest (str path))
                                 (throw boom)))
                out (run-spec-at! run-pipeline spec
                                  {:quiet true :execution-opts {:checkpoint/root (str checkpoints)}}
                                  {})
                failed (str root "/work/failed/thrown.spec.edn")]
            (is (identical? boom (:thrown out)) "the caller gets the run's own exception")
            (is (fs/exists? failed) "the spec is filed under work/failed/")
            (is (not (fs/exists? (str root "/work/in-progress/thrown.spec.edn"))))
            (is (some? @manifest) "the pipeline saw the root given in the execution options")
            (is (= (str (fs/absolutize failed))
                   (:workflow/spec-path (read-string (slurp @manifest))))
                "the manifest under that root points at work/failed/")))))))

(deftest ^{:stratum 1} a-failed-move-still-rethrows-the-runs-exception-test
  (testing "the move to work/failed/ fails after the move to in-progress succeeded"
    (with-work-spec
      (fn [root spec]
        (let [boom (ex-info "pipeline exploded" {})
              real-move fs/move
              moves (atom 0)
              err (java.io.StringWriter.)
              out (binding [*err* err]
                    (run-spec-at! (fn [& _] (throw boom)) spec {:quiet true}
                                  {#'fs/move (fn [& args]
                                               (if (= 1 (swap! moves inc))
                                                 (apply real-move args)
                                                 (throw (java.io.IOException. "disk full"))))}))]
          (is (identical? boom (:thrown out)) "the move's failure does not replace it")
          (is (fs/exists? (str root "/work/in-progress/thrown.spec.edn")) "the spec stays where the move failed")
          (is (str/includes? (str err) "disk full") "the failure is warned about on stderr"))))))

(deftest ^{:stratum 1} an-interrupted-run-leaves-its-spec-in-progress-test
  (testing "an interruption is a cancellation, so the spec stays where a cancelled run's does"
    (with-work-spec
      (fn [root spec]
        (let [interrupted (InterruptedException. "run interrupted")
              out (run-spec-at! (fn [& _] (throw interrupted)) spec {:quiet true} {})]
          (is (identical? interrupted (:thrown out)) "the caller gets the run's own exception")
          (is (fs/exists? (str root "/work/in-progress/thrown.spec.edn")) "the spec stays in work/in-progress/")
          (is (not (fs/exists? (str root "/work/failed/thrown.spec.edn")))))))))

(comment ::thrown-run-spec)
