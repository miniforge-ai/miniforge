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
(ns cache-clojure-deps-test
  "The CI action that caches Clojure dependencies, and the workflows that
   use it."
  (:require
   [babashka.fs :as fs]
   [clj-yaml.core :as yaml]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} action-dir "./.github/actions/cache-clojure-deps")

(def ^{:stratum 0} on-main "github.ref == 'refs/heads/main'")

(def ^{:stratum 0} off-main "github.ref != 'refs/heads/main'")

(defn ^{:stratum 0} read-yaml [path]
  (yaml/parse-string (slurp (str path))))

(defn ^{:stratum 0} uses?
  "True when `step` runs the action whose name starts with `prefix`."
  [prefix step]
  (str/starts-with? (get step :uses "") prefix))

(defn ^{:stratum 0} caches-maven?
  "True when `step` names the Maven repository itself, as a cache of its
   own would."
  [step]
  (str/includes? (str (get-in step [:with :path])) ".m2"))

(defn ^{:stratum 0} latest?
  "True when `step` installs whatever version of a tool is newest."
  [step]
  (some #{"latest"} (vals (:with step))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} action-steps []
  (get-in (read-yaml (str action-dir "/action.yml")) [:runs :steps]))

(defn ^{:stratum 1} workflow-steps []
  (for [file (fs/glob ".github/workflows" "*.yml")
        [_ job] (:jobs (read-yaml file))
        step (:steps job)]
    step))

(defn ^{:stratum 1} clojure-jobs
  "The steps of each ci.yml job that installs Clojure or Babashka, by job
   id."
  []
  (into {}
        (for [[id {:keys [steps]}] (:jobs (read-yaml ".github/workflows/ci.yml"))
              :when (some #(uses? "DeLaGuardo/setup-clojure@" %) steps)]
          [id steps])))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} only-main-saves-test
  (testing "given the action → main restores and saves, and every other ref only restores"
    (let [[main other :as steps] (action-steps)]
      (is (= 2 (count steps)))
      (is (= on-main (:if main)))
      (is (uses? "actions/cache@" main))
      (is (= off-main (:if other)))
      (is (uses? "actions/cache/restore@" other)))))

(deftest ^{:stratum 2} both-steps-name-one-cache-test
  (testing "given the action → a pull request reads the paths and keys main saves"
    (is (apply = (map :with (action-steps))))))

(deftest ^{:stratum 2} each-job-has-its-own-cache-test
  (testing "given the action → the key names the job, then the files that declare dependencies; a miss falls back to the job's newest cache, then any job's"
    (let [{:keys [key restore-keys]} (:with (first (action-steps)))]
      (is (= "clojure-jobs-${{ runner.os }}-${{ github.job }}${{ inputs.suffix }}-${{ hashFiles('bb.edn', 'deps.edn', '**/deps.edn') }}" key))
      (is (= ["clojure-jobs-${{ runner.os }}-${{ github.job }}${{ inputs.suffix }}-" "clojure-jobs-${{ runner.os }}-"]
             (str/split-lines restore-keys))))))

(deftest ^{:stratum 2} matrix-cache-test
  (testing "The first suite to finish cannot claim the other suites' cache"
    (let [steps (:suites (clojure-jobs))]
      (is (= ["-${{ matrix.suite }}"]
             (for [step steps :when (uses? action-dir step)]
               (get-in step [:with :suffix])))))))

(deftest ^{:stratum 2} workflows-cache-through-the-action-test
  (testing "given every workflow → none caches Maven dependencies under a key of its own"
    (let [steps (workflow-steps)]
      (is (some #(uses? action-dir %) steps) "the workflows were read")
      (is (empty? (filter caches-maven? steps)))))
  (testing "given each CI job that installs Clojure or Babashka → it uses the action, but for the one that can write to the repository"
    (let [jobs (clojure-jobs)]
      (is (contains? jobs :babashka-minimum))
      (is (= (disj (set (keys jobs)) :stable-tag)
             (set (for [[id steps] jobs :when (some #(uses? action-dir %) steps)] id)))))))

(deftest ^{:stratum 2} workflows-install-pinned-tools-test
  (testing "given every workflow → each installs a pinned Clojure and Babashka: another version needs a Clojure that no cache holds"
    (let [installs (filter #(uses? "DeLaGuardo/setup-clojure@" %) (workflow-steps))]
      (is (seq installs) "the workflows were read")
      (is (empty? (filter latest? installs))))))
