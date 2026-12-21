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
(ns ai.miniforge.workflow.runner-environment-test
  "Regression tests for runner-environment's base-sha capture and phase-boundary persistence guard behavior."
  (:require [ai.miniforge.workflow.isolation-test-support :as isolation]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.dag-executor.interface :as dag]
            [ai.miniforge.workflow.runner-environment :as env]
            [ai.miniforge.workflow.environment-test-fixtures :as fixture]
            [ai.miniforge.workflow.environment-records :as records]
            [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} acquire-local! [acquire!]
  (with-redefs [dag/create-executor-registry identity
                dag/select-executor (constantly ::stub)
                dag/executor-type (constantly :worktree)
                dag/executor-available? (constantly (dag/ok {:available? true}))
                dag/acquire-environment! acquire!]
    (env/acquire-execution-environment! (random-uuid) {:execution-mode :local})))

(defn- ^{:stratum 0} fail-acquisition! [failure & _] (throw+ failure))

(defn- ^{:stratum 0} persistence-context [worktree]
  (cond-> {:execution/executor ::stub-executor :execution/environment-id (random-uuid)}
    worktree (assoc :execution/worktree-path worktree)))

(defn- ^{:stratum 0} persist! [calls & _]
  (swap! calls inc)
  (dag/ok {:persisted? false}))

(defn- ^{:stratum 0} sh!
  "Run a shell command and throw ex-info when exit != 0."
  [& args]
  (let [r (apply shell/sh args)]
    (when-not (zero? (:exit r))
      (throw (ex-info (str "shell command failed: " (pr-str args))
                      {:cmd args :exit (:exit r) :err (:err r) :out (:out r)})))
    r))

(deftest ^{:stratum 0} normalized-environment-metadata-is-always-a-map-test
  (testing "valid metadata maps are preserved"
    (is (= {:base-branch "main"}
           (records/normalized-metadata
            {:metadata {:base-branch "main"}}))))
  (testing "absent and malformed metadata becomes an empty map"
    (doseq [env-value [{}
                       {:metadata nil}
                       {:metadata false}
                       {:metadata :not-a-map}
                       {:metadata 42}
                       {:metadata []}]]
      (is (= {} (records/normalized-metadata env-value))))))

(deftest ^{:stratum 0} build-env-record-omits-base-sha-when-no-git-test
  (testing "non-git worktree → :base-sha absent, no crash"
    (let [non-git-dir (str (System/getProperty "java.io.tmpdir") "/m1-no-git-"
                           (random-uuid))]
      (.mkdirs (io/file non-git-dir))
      (try
        (let [fns (fixture/executor-functions non-git-dir {})
              record (env/build-env-record ::stub (random-uuid) :local {} fns)]
          (is (some? record))
          (is (not (contains? (:environment-metadata record) :base-sha))
              ":base-sha must be absent (not nil) when HEAD can't be read"))
        (finally
          (.delete (io/file non-git-dir)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-local-acquisition-refusal-cannot-fall-back-to-the-callers-workspace
  (try+
    (acquire-local! (constantly (dag/err :worktree-submodule-init-failed "pinned revision unavailable")))
    (is false "Refused worktree acquisition must abort even without an expected-start-commit guard.")
    (catch [:anomaly/category :anomalies.executor/acquisition-failed] failure
      (is (= :worktree-submodule-init-failed (get-in failure [:acquisition/error :code]))))))

(deftest ^{:stratum 1} test-unexpected-local-acquisition-exceptions-retain-the-existing-fallback
  (is (nil? (acquire-local! (partial fail-acquisition! (Exception. "fixture acquisition failure"))))))

(deftest ^{:stratum 1} test-local-acquisition-preserves-wrapped-critical-causes
  (doseq [failure [(Error. "fixture fatal acquisition") (InterruptedException. "fixture interrupted acquisition")]]
    (Thread/interrupted)
    (try+
      (acquire-local! (partial fail-acquisition! (Exception. "fixture wrapper" failure)))
      (is false "Critical acquisition causes must propagate.")
      (catch Object _
        (let [caught (:throwable &throw-context)
              interrupted? (.isInterrupted (Thread/currentThread))]
          (is (identical? failure caught))
          (is (= (instance? InterruptedException failure) interrupted?))))
      (finally (Thread/interrupted)))))

(deftest ^{:stratum 1} persist-at-phase-boundary-guards-on-worktree-test
  (testing "an executor + env-id but NO :execution/worktree-path -> the persist
            never runs; it must not fall back to committing the process CWD (the
            leak that let a sandboxless run-pipeline commit into the live repo)"
    (let [calls (atom 0)]
      (with-redefs [dag/persist-workspace! (partial persist! calls)]
        (let [outcome (env/persist-workspace-at-phase-boundary!
                       (persistence-context nil)
                       {})]
          (is (nil? outcome) "no worktree -> no persist -> nil")
          (is (zero? @calls) "persist-workspace! is never invoked without a worktree")))))
  (testing "a configured worktree-path DOES run the persist"
    (let [calls (atom 0)]
      (with-redefs [dag/persist-workspace! (partial persist! calls)]
        (env/persist-workspace-at-phase-boundary!
         (persistence-context "/tmp/sandbox-worktree")
         {})
        (is (= 1 @calls) "persist runs when a worktree is configured")))))

(defn- ^{:stratum 1} with-temp-git-repo
  "Initialise a temp git repo with one commit and pass its path to f.
   Every shell call is checked for a zero exit code — a silent failure
   would leave an unborn branch and cause `git rev-parse HEAD` to return
   the literal string 'HEAD' instead of a SHA, producing a misleading
   test failure downstream."
  [f]
  (let [dir (str (System/getProperty "java.io.tmpdir") "/m1-base-sha-"
                 (random-uuid))]
    (.mkdirs (io/file dir))
    (try
      (sh! "git" "init" "-q" "-b" "main" :dir dir)
      (sh! "git" "-C" dir "config" "user.email" "test@local")
      (sh! "git" "-C" dir "config" "user.name" "Test")
      (sh! "git" "-C" dir "config" "commit.gpgsign" "false")
      (sh! "git" "-C" dir "commit" "--allow-empty" "-m" "seed")
      (f dir)
      (finally
        (doseq [^java.io.File fp (reverse (file-seq (io/file dir)))]
          (.delete fp))))))

(defn- ^{:stratum 1} assert-base-sha [dir]
  (let [expected-sha (str/trim (:out (sh! "git" "-C" dir "rev-parse" "HEAD")))
        fns (fixture/executor-functions dir {:base-branch "main"})
        record (env/build-env-record ::stub-executor (random-uuid) :local {} fns)]
    (is (some? record))
    (is (= dir (:worktree-path record)))
    (is (= expected-sha (get-in record [:environment-metadata :base-sha]))
        "build-env-record sets :base-sha to resolved worktree HEAD SHA")
    (is (= "main" (get-in record [:environment-metadata :base-branch]))
        "pre-existing metadata fields must survive the merge")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} build-env-record-captures-base-sha-test
  ;; The watcher in M2 needs to know what SHA each in-flight workflow
  ;; was acquired at to run the `git merge-base --is-ancestor` ancestry
  ;; check against a freshly-merged PR's SHA. Pin the capture here so
  ;; a regression that drops the field surfaces at test time.
  (testing "[:environment-metadata :base-sha] is populated from worktree HEAD"
    (with-temp-git-repo assert-base-sha)))

;; Every pipeline this namespace runs acquires its worktree from a
;; throwaway host repository and checkpoints into a throwaway root — never
;; the checkout the test JVM was launched in, never `~/.miniforge`.
(clojure.test/use-fixtures :once isolation/with-isolated-host)

(comment ::environment-record-regressions)
