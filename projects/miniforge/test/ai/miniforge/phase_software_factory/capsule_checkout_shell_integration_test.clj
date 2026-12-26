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
(ns ai.miniforge.phase-software-factory.capsule-checkout-shell-integration-test
  "A governed run's phases read implement's files from the capsule's
   checkout, which the agent edited, not the host worktree, which holds the
   base. A local shell in a temporary directory stands in for the capsule.
   Each test spawns a shell per file read, so it sits with the project's
   tests; `capsule_checkout_test` covers the same reader with its shell
   stubbed."
  (:require
   [ai.miniforge.phase-software-factory.capsule-checkout :as sut]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} local-sh
  "An execute! stand-in that records each command in `calls` and runs it
   with `sh -c` in the opts' workdir, as the OCI and Kubernetes executors
   do in a capsule."
  [calls]
  (fn [_executor _env-id command {:keys [workdir]}]
    (swap! calls conj command)
    (let [{:keys [exit out err]} (shell/sh "sh" "-c" command :dir workdir)]
      {:ok? true :data {:exit-code exit :stdout out :stderr err}})))

(defn- ^{:stratum 0} write!
  "Write `files` ({path content}) under `dir`."
  [dir files]
  (doseq [[path content] files]
    (io/make-parents (io/file dir path))
    (spit (io/file dir path) content)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-checkouts
  "Call `f` with a host worktree holding the base and a capsule checkout
   holding the agent's edit and a file it created, with links into the
   checkout and out of it."
  [f]
  (let [host    (str (fs/create-temp-dir {:prefix "host-worktree-"}))
        capsule (str (fs/create-temp-dir {:prefix "capsule-checkout-"}))]
    (try+
      (write! host {"src/a.clj" "base"})
      (write! capsule {"src/a.clj" "edited" "src/new.clj" "created"})
      (fs/create-sym-link (fs/path capsule "src/in.clj") (fs/path capsule "src/a.clj"))
      (fs/create-sym-link (fs/path capsule "src/out.clj") (fs/path host "src/a.clj"))
      (f host capsule)
      (finally
        (fs/delete-tree host)
        (fs/delete-tree capsule)))))

(defn- ^{:stratum 1} governed-ctx
  "A governed run's context, its capsule a local shell in `capsule`."
  [host capsule calls]
  {:execution/mode             :governed
   :execution/execute-fn       (local-sh calls)
   :execution/executor         :executor
   :execution/environment-id   "env-1"
   :execution/worktree-path    host
   :execution/capsule-workdir  capsule})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-files-in-scope-are-loaded-from-the-capsule-checkout
  (with-checkouts
    (fn [host capsule]
      (let [calls  (atom [])
            target (sut/capsule-target (governed-ctx host capsule calls) host)
            entry  (fn [path content] {:path path :content content :truncated? false :lines 1})]
        (write! capsule {"src/long.clj" "1\n2\n3"})
        (testing "given paths in and out of the checkout → only the capsule's files inside it, others left out"
          (is (= [(entry "src/a.clj" "edited") (entry "src/new.clj" "created")]
                 (sut/load-files-in-scope target ["src/a.clj" "missing.clj" "src/out.clj" "../x.clj"
                                                  "/etc/hosts" "src/new.clj"] {}))))
        (testing "given limits → at most :max-files paths read, each cut to :max-lines-per-file"
          (reset! calls [])
          (is (= [{:path "src/long.clj" :content "1\n2" :truncated? true :lines 2}]
                 (sut/load-files-in-scope target ["src/long.clj" "src/a.clj"] {:max-files 1 :max-lines-per-file 2})))
          (is (= 1 (count @calls))))))))
