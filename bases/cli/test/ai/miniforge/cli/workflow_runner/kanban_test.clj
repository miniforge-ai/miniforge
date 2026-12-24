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
(ns ai.miniforge.cli.workflow-runner.kanban-test
  "Tests for work spec kanban lifecycle — provenance tracking and file moves."
  (:require
   [clojure.test :refer [deftest testing is use-fixtures]]
   [clojure.string :as str]
   [babashka.fs :as fs]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.workflow-runner.lifecycle :as lifecycle]
   [ai.miniforge.cli.workflow-runner.spec-kanban :as kanban]
   [ai.miniforge.workflow.interface :as workflow]))

;------------------------------------------------------------------------------ Layer 0

;; ============================================================================
;; Helpers
;; ============================================================================
(def ^{:stratum 0} ^:dynamic *test-dir* nil)

(defn ^{:stratum 0} with-temp-work-dir [f]
  (let [dir (str (fs/create-temp-dir {:prefix "kanban-test-"}))]
    (binding [*test-dir* dir]
      (try
        (f)
        (finally
          (fs/delete-tree dir))))))

(deftest ^{:stratum 0} move-spec-to-in-progress-non-work-spec-test
  (testing "non-work spec provenance is returned unchanged"
    (let [provenance {:source-file "/tmp/not-a-work-spec.edn"}]
      (is (= provenance (kanban/move-spec-to-in-progress! provenance))))))

;; ============================================================================
;; failure-message
;; ============================================================================
(deftest ^{:stratum 0} failure-message-with-errors-test
  (testing "reports the first error's :message, not the printed entry"
    (let [result {:execution/errors [{:type :gate-failed :message "lint failed"}]
                  :execution/status :failed}
          msg (#'lifecycle/failure-message result)]
      (is (= "lint failed" msg)))))

(deftest ^{:stratum 0} failure-message-with-messageless-map-error-test
  (testing "a map entry carrying no :message falls back to its printed form"
    (let [result {:execution/errors [{:type :gate-failed}]
                  :execution/status :failed}
          msg (#'lifecycle/failure-message result)]
      (is (= (str {:type :gate-failed}) msg)))))

(deftest ^{:stratum 0} failure-message-with-non-map-error-test
  (testing "a plain-string entry is used as-is"
    (let [result {:execution/errors ["compile failed"]
                  :execution/status :failed}
          msg (#'lifecycle/failure-message result)]
      (is (= "compile failed" msg)))))

(deftest ^{:stratum 0} failure-message-without-errors-test
  (testing "includes execution status when no errors"
    (let [result {:execution/errors []
                  :execution/status :failed}
          msg (#'lifecycle/failure-message result)]
      (is (str/includes? msg "failed")))))

(deftest ^{:stratum 0} failure-message-nil-errors-test
  (testing "handles nil errors gracefully"
    (let [result {:execution/status :timeout}
          msg (#'lifecycle/failure-message result)]
      (is (str/includes? msg "timeout")))))

(deftest ^{:stratum 0} finish-spec-on-throw-non-work-spec-is-noop-test
  (testing "finish-spec-on-throw! is a no-op for non-work-spec provenance, returns nil"
    (let [provenance {:source-file "/tmp/not-a-work-spec.edn"}]
      (is (nil? (kanban/finish-spec-on-throw! provenance {:run-id "exec-200" :checkpoint-root "/nonexistent-root"}))
          "returns nil for non-work spec"))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create-work-spec!
  "Create a dummy spec file at work/<name> inside the test dir."
  [name]
  (let [work-dir (str *test-dir* "/work")
        path (str work-dir "/" name)]
    (fs/create-dirs work-dir)
    (spit path "{:spec/title \"test\"}")
    path))

(defmacro ^{:stratum 1} with-test-kanban
  "Redirect kanban dirs and work-spec? predicate to use the temp test dir."
  [& body]
  `(let [prefix# (str *test-dir* "/work/")]
     (with-redefs [kanban/work-dirs {:in-progress (str *test-dir* "/work/in-progress")
                                  :done (str *test-dir* "/work/done")
                                  :failed (str *test-dir* "/work/failed")}
                   kanban/work-spec? (fn [provenance#]
                                    (when-let [src# (:source-file provenance#)]
                                      (str/starts-with? (str src#) prefix#)))]
       ~@body)))

;------------------------------------------------------------------------------ Layer 2

;; ============================================================================
;; move-spec-to-in-progress! returns updated provenance
;; ============================================================================
(deftest ^{:stratum 2} move-spec-to-in-progress-returns-updated-provenance-test
  (testing "provenance source-file is updated to the new in-progress path"
    (let [spec-path (create-work-spec! "test.spec.edn")
          provenance {:source-file spec-path}]
      (with-test-kanban
        (let [updated (kanban/move-spec-to-in-progress! provenance)]
          (is (= (str *test-dir* "/work/in-progress/test.spec.edn")
                 (:source-file updated)))
          (is (fs/exists? (:source-file updated)))
          (is (not (fs/exists? spec-path))))))))

(deftest ^{:stratum 2} move-spec-on-completion-uses-updated-provenance-test
  (testing "after move-to-in-progress, move-on-completion finds the file"
    (let [spec-path (create-work-spec! "lifecycle.spec.edn")
          provenance {:source-file spec-path}]
      (with-test-kanban
        (let [updated (kanban/move-spec-to-in-progress! provenance)]
          ;; Simulate successful completion
          (kanban/move-spec-on-completion! updated {:execution/status :completed})
          (is (fs/exists? (str *test-dir* "/work/done/lifecycle.spec.edn")))
          (is (not (fs/exists? (:source-file updated)))))))))

(deftest ^{:stratum 2} move-spec-on-failure-uses-updated-provenance-test
  (testing "failed workflow moves spec to failed directory"
    (let [spec-path (create-work-spec! "broken.spec.edn")
          provenance {:source-file spec-path}]
      (with-test-kanban
        (let [updated (kanban/move-spec-to-in-progress! provenance)]
          (kanban/move-spec-on-completion! updated {:execution/status :failed})
          (is (fs/exists? (str *test-dir* "/work/failed/broken.spec.edn")))
          (is (not (fs/exists? (:source-file updated)))))))))

;; ============================================================================
;; finish-spec-on-throw! tests
;; ============================================================================
(deftest ^{:stratum 2} finish-spec-on-throw-moves-to-failed-test
  (testing "thrown run moves spec from in-progress to failed"
    (let [spec-path (create-work-spec! "throw.spec.edn")
          provenance {:source-file spec-path}]
      (with-test-kanban
        (let [updated (kanban/move-spec-to-in-progress! provenance)]
          ;; No owner: only the file moves, and record-spec-path! is never reached.
          (kanban/finish-spec-on-throw! updated nil)
          (is (fs/exists? (str *test-dir* "/work/failed/throw.spec.edn"))
              "spec file lands in work/failed/")
          (is (not (fs/exists? (:source-file updated)))
              "spec file is absent from work/in-progress/"))))))

(deftest ^{:stratum 2} finish-spec-on-throw-repoints-manifest-test
  (testing "thrown run calls record-spec-path! with the owned id, absolute path, and the pinned root"
    (let [spec-path (create-work-spec! "manifest-throw.spec.edn")
          provenance {:source-file spec-path}
          recorded (atom nil)]
      (with-test-kanban
        (let [updated (kanban/move-spec-to-in-progress! provenance)]
          (with-redefs [workflow/record-spec-path! (fn [id path opts] (reset! recorded [id path opts]))
                        workflow/with-run-owner (fn [_root _id f] (f))]
            (kanban/finish-spec-on-throw! updated {:run-id "exec-100" :checkpoint-root "/tmp/checkpoints"}))
          (is (= "exec-100" (first @recorded))
              "workflow-id passed to record-spec-path!")
          (is (str/ends-with? (second @recorded) "work/failed/manifest-throw.spec.edn")
              "absolute failed path passed to record-spec-path!")
          (is (= {:checkpoint/root "/tmp/checkpoints"} (nth @recorded 2))
              "the pinned root passed to record-spec-path!"))))))

(deftest ^{:stratum 2} finish-spec-on-throw-no-manifest-moves-to-failed-test
  (testing "thrown run still moves to failed when record-spec-path! returns nil (no manifest)"
    (let [spec-path (create-work-spec! "no-manifest-throw.spec.edn")
          provenance {:source-file spec-path}
          err (java.io.StringWriter.)]
      (with-test-kanban
        (let [updated (kanban/move-spec-to-in-progress! provenance)]
          (with-redefs [workflow/record-spec-path! (fn [& _] nil)
                        workflow/with-run-owner (fn [_root _id f] (f))]
            (binding [*err* err]
              (kanban/finish-spec-on-throw! updated {:run-id "exec-no-manifest" :checkpoint-root "/tmp/checkpoints"})))
          (is (fs/exists? (str *test-dir* "/work/failed/no-manifest-throw.spec.edn"))
              "spec moves to failed even when no manifest exists")
          (is (str/blank? (str err))
              "no warning printed when record-spec-path! returns nil"))))))

(deftest ^{:stratum 2} finish-spec-on-throw-repoint-failure-prints-stderr-test
  (testing "thrown run warns on stderr when record-spec-path! returns an anomaly"
    (let [spec-path (create-work-spec! "repoint-fail.spec.edn")
          provenance {:source-file spec-path}
          err (java.io.StringWriter.)]
      (with-test-kanban
        (let [updated (kanban/move-spec-to-in-progress! provenance)]
          (with-redefs [workflow/record-spec-path! (fn [& _]
                                                     (anomaly/anomaly :fault "lock busy" {}))
                        workflow/with-run-owner (fn [_root _id f] (f))]
            (binding [*err* err]
              (is (nil? (kanban/finish-spec-on-throw! updated {:run-id "exec-repoint-fail" :checkpoint-root "/tmp/checkpoints"}))
                  "returns nil when repoint returns an anomaly")))
          (is (fs/exists? (str *test-dir* "/work/failed/repoint-fail.spec.edn"))
              "spec file landed in work/failed/ despite repoint failure")
          (is (str/includes? (str err) "lock busy")
              "anomaly message appears in stderr warning"))))))

(deftest ^{:stratum 2} finish-spec-on-throw-move-failure-prints-stderr-test
  (testing "finish-spec-on-throw! prints to stderr and returns nil on move failure, does not rethrow"
    (let [spec-path (create-work-spec! "move-fail.spec.edn")
          provenance {:source-file spec-path}
          err (java.io.StringWriter.)]
      (with-test-kanban
        (let [updated (kanban/move-spec-to-in-progress! provenance)]
          ;; Force fs/move to throw, simulating a disk or permission failure.
          (with-redefs [fs/move (fn [& _] (throw (java.io.IOException. "disk full")))]
            (binding [*err* err]
              (is (nil? (kanban/finish-spec-on-throw! updated nil))
                  "returns nil on move failure"))))
        (is (pos? (count (str err)))
            "something was printed to stderr")))))

(deftest ^{:stratum 2} finish-spec-on-throw-leaves-a-retrys-spec-alone-test
  (testing "a retry holds the run's owner lock again: nothing moves, and the refusal is warned about"
    (let [spec-path (create-work-spec! "retry-owned.spec.edn")
          provenance {:source-file spec-path}
          err (java.io.StringWriter.)
          run-id (str (random-uuid))
          repointed (atom false)]
      (with-test-kanban
        (let [updated (kanban/move-spec-to-in-progress! provenance)
              root (str *test-dir* "/checkpoints")]
          (with-redefs [workflow/record-spec-path! (fn [& _] (reset! repointed true) nil)]
            (workflow/with-run-owner root run-id
              (fn []
                (binding [*err* err]
                  (kanban/finish-spec-on-throw! updated {:run-id run-id :checkpoint-root root})))))
          (is (fs/exists? (:source-file updated)) "the spec stays where the retry runs it")
          (is (not @repointed) "the retry's manifest is not repointed")
          (is (str/includes? (str err) run-id) "the warning names the run the retry holds"))))))

(use-fixtures :each with-temp-work-dir)
