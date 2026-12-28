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
   work/in-progress/. The fake pipelines call `:on-run-thrown` as
   run-pipeline does when a run throws while it holds its owner lock. A run
   that returned before printing its result threw is filed from its result.

   Layer 0: with-work-spec
   Layer 1: tests"
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.workflow-runner :as runner]
   [ai.miniforge.cli.workflow-runner.display :as display]
   [ai.miniforge.cli.workflow-runner.spec-kanban :as kanban]
   [ai.miniforge.cli.workflow-runner.spec-run-harness :as harness]
   [slingshot.slingshot :refer [throw+]]))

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
   SPEC, with OPTS and OVERRIDES; SPEC-KEYS are merged into the spec map."
  ([run-pipeline spec opts overrides]
   (run-spec-at! run-pipeline spec opts overrides {}))
  ([run-pipeline spec opts overrides spec-keys]
   (harness/run-spec! run-pipeline
                      (merge {#'kanban/start-spec! kanban/start-spec!} overrides)
                      {:spec (merge {:spec/title "t" :spec/workflow-type :quick-fix
                                     :spec/provenance {:source-file spec}}
                                    spec-keys)
                       :opts opts})))

(defn- ^{:stratum 0} write-manifest!
  "Write a manifest for run RUN-ID under ROOT naming SPEC-PATH; returns its path."
  [root run-id spec-path]
  (let [path (fs/path root (str run-id) "manifest.edn")]
    (fs/create-dirs (fs/parent path))
    (spit (str path) (pr-str {:workflow/id run-id :workflow/spec-path spec-path :workflow/spec-hash "h"}))
    (str path)))

(defn- ^{:stratum 0} owner-throwing
  "A fake run-pipeline that, as the run's owner under ROOT-FN's root,
   calls BEFORE with its options, reports THROWN to `:on-run-thrown` and
   throws it."
  [root-fn thrown before]
  (fn [_workflow _input opts]
    (before opts)
    ((:on-run-thrown opts) (:workflow-id opts) (root-fn opts) thrown thrown)
    (throw thrown)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-thrown-run-files-its-spec-and-rethrows-its-own-exception-test
  (testing "the pipeline wrote a manifest under the run's own root, then threw as its owner"
    (with-work-spec
      (fn [root spec]
        (fs/with-temp-dir [checkpoints {:prefix "thrown-run-root-"}]
          (let [boom (ex-info "pipeline exploded" {:cause :test})
                manifest (atom nil)
                write! #(reset! manifest (write-manifest! (:checkpoint/root %) (:workflow-id %) "in-progress"))
                out (run-spec-at! (owner-throwing :checkpoint/root boom write!) spec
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

(deftest ^{:stratum 1} a-failed-move-is-warned-about-once-and-the-run-rethrown-test
  (testing "the move to work/failed/ fails under the owner lock; the catch does not retry it"
    (with-work-spec
      (fn [root spec]
        (let [boom (ex-info "pipeline exploded" {})
              real-move fs/move
              moves (atom 0)
              err (java.io.StringWriter.)
              out (binding [*err* err]
                    (run-spec-at! (owner-throwing :checkpoint/root boom identity) spec {:quiet true}
                                  {#'fs/move (fn [& args]
                                               (if (= 1 (swap! moves inc))
                                                 (apply real-move args)
                                                 (throw (java.io.IOException. "disk full"))))}))]
          (is (identical? boom (:thrown out)) "the move's failure does not replace it")
          (is (fs/exists? (str root "/work/in-progress/thrown.spec.edn")) "the spec stays where the move failed")
          (is (= 2 @moves) "one move to in-progress, one attempt at work/failed/")
          (is (str/includes? (str err) "disk full") "the failure is warned about on stderr"))))))

(deftest ^{:stratum 1} a-run-id-set-by-execution-opts-is-the-manifest-repointed-test
  (testing ":execution-opts sets the id the pipeline owns and checkpoints under"
    (with-work-spec
      (fn [root spec]
        (fs/with-temp-dir [checkpoints {:prefix "thrown-run-root-"}]
          (let [run-id (random-uuid)
                manifest (write-manifest! (str checkpoints) run-id "in-progress")]
            (run-spec-at! (owner-throwing :checkpoint/root (ex-info "boom" {}) identity) spec
                          {:quiet true :execution-opts {:checkpoint/root (str checkpoints)
                                                        :workflow-id run-id}}
                          {})
            (is (= (str (fs/absolutize (str root "/work/failed/thrown.spec.edn")))
                   (:workflow/spec-path (read-string (slurp manifest))))
                "the manifest under the id the run owned follows the spec")))))))

(deftest ^{:stratum 1} the-manifest-repointed-is-under-the-root-the-run-pinned-test
  (testing "the root alias is retargeted while the run holds its pinned physical path"
    (with-work-spec
      (fn [root spec]
        (fs/with-temp-dir [pinned {:prefix "thrown-run-pinned-"}]
          (fs/with-temp-dir [alias-target {:prefix "thrown-run-alias-"}]
            (let [run-id (random-uuid)
                  ours (write-manifest! (str pinned) run-id "in-progress")
                  other (write-manifest! (str alias-target) run-id "other.spec.edn")]
              (run-spec-at! (owner-throwing (constantly (str pinned)) (ex-info "boom" {}) identity) spec
                            {:quiet true :execution-opts {:checkpoint/root (str alias-target)
                                                          :workflow-id run-id}}
                            {})
              (is (= (str (fs/absolutize (str root "/work/failed/thrown.spec.edn")))
                     (:workflow/spec-path (read-string (slurp ours))))
                  "the manifest under the pinned root follows the spec")
              (is (= "other.spec.edn" (:workflow/spec-path (read-string (slurp other))))
                  "the manifest under the alias's current target is left alone"))))))))

(deftest ^{:stratum 1} a-run-that-threw-before-owning-only-moves-its-spec-test
  (testing "the pipeline threw before taking the owner lock: a manifest under the id is another run's"
    (with-work-spec
      (fn [root spec]
        (fs/with-temp-dir [checkpoints {:prefix "thrown-run-root-"}]
          (let [run-id (random-uuid)
                manifest (write-manifest! (str checkpoints) run-id "earlier.spec.edn")
                out (run-spec-at! (fn [& _] (throw (ex-info "no root" {}))) spec
                                  {:quiet true :execution-opts {:checkpoint/root (str checkpoints)
                                                                :workflow-id run-id}}
                                  {})]
            (is (some? (:thrown out)))
            (is (fs/exists? (str root "/work/failed/thrown.spec.edn")) "the spec is filed")
            (is (= "earlier.spec.edn" (:workflow/spec-path (read-string (slurp manifest))))
                "the manifest under the id is left alone")))))))

(deftest ^{:stratum 1} a-refused-start-leaves-the-live-runs-spec-and-manifest-alone-test
  (testing "another process holds the run id's owner lock, so the start is refused and the spec stays"
    (with-work-spec
      (fn [root spec]
        (fs/with-temp-dir [checkpoints {:prefix "thrown-run-root-"}]
          (let [run-id (random-uuid)
                manifest (write-manifest! (str checkpoints) run-id "live-owner.spec.edn")
                ;; As run-pipeline does when the owner lock is busy: it throws
                ;; the lock's anomaly, which names the live owner, before it
                ;; owns the run, so :on-run-thrown is never called.
                refused (fn [& _] (throw+ (anomaly/anomaly :conflict "the run is live"
                                                           {:workflow/run-id run-id
                                                            :run/owner {:owner/pid 1}})))
                out (run-spec-at! refused spec
                                  {:quiet true :execution-opts {:checkpoint/root (str checkpoints)}}
                                  {} {:spec/metadata {:session-id run-id}})]
            (is (some? (:thrown out)) "the refusal reaches the caller")
            (is (fs/exists? (str root "/work/in-progress/thrown.spec.edn"))
                "the spec stays where the live run may be running it")
            (is (not (fs/exists? (str root "/work/failed/thrown.spec.edn"))))
            (is (= "live-owner.spec.edn" (:workflow/spec-path (read-string (slurp manifest))))
                "the live run's manifest still names its own spec")))))))

(deftest ^{:stratum 1} a-run-that-returned-before-printing-threw-is-filed-from-its-result-test
  (testing "the pipeline wrote a manifest and completed; printing the result then threw"
    (with-work-spec
      (fn [root spec]
        (fs/with-temp-dir [checkpoints {:prefix "thrown-run-root-"}]
          (let [manifest (atom nil)
                completes (fn [_workflow _input opts]
                            (reset! manifest (write-manifest! (:checkpoint/root opts) (:workflow-id opts) "in-progress"))
                            {:execution/status :completed
                             :execution/id (:workflow-id opts)
                             :execution/checkpoint-root (:checkpoint/root opts)})
                boom (ex-info "terminal gone" {})
                out (run-spec-at! completes spec
                                  {:quiet true :execution-opts {:checkpoint/root (str checkpoints)}}
                                  {#'kanban/finish-spec! kanban/finish-spec!
                                   #'display/print-result (fn [& _] (throw boom))})
                done (str root "/work/done/thrown.spec.edn")]
            (is (identical? boom (:thrown out)) "the caller gets the printing's exception")
            (is (fs/exists? done) "the completed run's spec is filed under work/done/")
            (is (not (fs/exists? (str root "/work/failed/thrown.spec.edn"))))
            (is (= (str (fs/absolutize done))
                   (:workflow/spec-path (read-string (slurp @manifest))))
                "the manifest follows the spec")))))))

(deftest ^{:stratum 1} a-failed-move-after-a-returned-run-keeps-the-runs-exception-test
  (testing "the run returned, printing threw, and the move to work/done/ failed"
    (with-work-spec
      (fn [root spec]
        (let [boom (ex-info "terminal gone" {})
              real-move fs/move
              moves (atom 0)
              cycles (atom 0)
              err (java.io.StringWriter.)
              out (binding [*err* err]
                    (run-spec-at! (constantly {:execution/status :completed}) spec {:quiet true}
                                  {#'kanban/finish-spec! kanban/finish-spec!
                                   #'runner/trigger-meta-loop-after-workflow!
                                   #(swap! cycles inc)
                                   #'display/print-result (fn [& _] (throw boom))
                                   #'fs/move (fn [& args]
                                               (if (= 1 (swap! moves inc))
                                                 (apply real-move args)
                                                 (throw (java.io.IOException. "disk full"))))}))]
          (is (identical? boom (:thrown out)) "the move's failure does not replace the run's exception")
          (is (fs/exists? (str root "/work/in-progress/thrown.spec.edn")) "the spec stays where the move failed")
          (is (str/includes? (str err) "disk full") "the failure is warned about on stderr")
          (is (= 1 @cycles) "the completed run's meta-loop cycle still runs"))))))

(deftest ^{:stratum 1} an-interrupted-run-leaves-its-spec-in-progress-test
  (testing "an interruption is a cancellation, so the spec stays where a cancelled run's does"
    (with-work-spec
      (fn [root spec]
        (let [interrupted (InterruptedException. "run interrupted")
              out (run-spec-at! (owner-throwing :checkpoint/root interrupted identity) spec {:quiet true} {})]
          (is (identical? interrupted (:thrown out)) "the caller gets the run's own exception")
          (is (fs/exists? (str root "/work/in-progress/thrown.spec.edn")) "the spec stays in work/in-progress/")
          (is (not (fs/exists? (str root "/work/failed/thrown.spec.edn")))))))))

(comment ::thrown-run-spec)
