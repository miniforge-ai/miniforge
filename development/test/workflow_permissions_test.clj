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
(ns workflow-permissions-test
  "What a workflow job that can write may run."
  (:require
   [babashka.fs :as fs]
   [clj-yaml.core :as yaml]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} can-write?
  "True when `permissions` grant a write. None at all take the
   repository's default, which may, so they count."
  [permissions]
  (or (contains? #{nil "write-all"} permissions)
      (and (map? permissions) (some #{"write"} (vals permissions)))))

(defn ^{:stratum 0} third-party?
  "True when `action` is neither this repository's nor GitHub's own."
  [action]
  (not (re-find #"^(\./|actions/)" action)))

(defn ^{:stratum 0} restores-cache?
  "True when a step can restore what another job left in a cache: a cache
   action, the Clojure setup unless told not to, and the language setups
   when told to."
  [{:keys [uses with]}]
  (or (re-find #"^(actions/cache|\./\.github/actions/cache-)" uses)
      (and (re-find #"^DeLaGuardo/setup-clojure@" uses) (not (true? (:invalidate-cache with))))
      (and (re-find #"^actions/setup-" uses) (some? (:cache with)))))

(defn ^{:stratum 0} pinned? [action]
  (re-find #"@[0-9a-f]{40}$" action))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} steps-that-can-write
  "Each step of a job with write access that runs an action."
  []
  (for [file (fs/glob ".github/workflows" "*.yml")
        :let [workflow (yaml/parse-string (slurp (str file)))]
        [_ job] (:jobs workflow)
        :when (can-write? (get job :permissions (:permissions workflow)))
        step (filter :uses (:steps job))]
    step))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-job-that-can-write-runs-only-pinned-third-party-actions-test
  (testing "given every job with write access → each third-party action it runs is pinned to a commit"
    (let [actions (filter third-party? (map :uses (steps-that-can-write)))]
      (is (seq actions) "the workflows were read")
      (is (empty? (remove pinned? actions))))))

(deftest ^{:stratum 2} a-job-that-can-write-restores-no-cache-test
  (testing "given every job with write access → it runs nothing that another job left in a cache"
    (is (empty? (filter restores-cache? (steps-that-can-write))))))
