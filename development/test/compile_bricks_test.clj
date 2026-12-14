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
(ns compile-bricks-test
  "`bb compile`'s workspace half: which directories it compiles, and on
   which classpath."
  (:require
   [babashka.fs :as fs]
   [babashka.process :as p]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [clojure.tools.build.api :as b]))

(load-file "compile_bricks.clj")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} source-dirs (resolve 'compile-bricks/source-dirs))

(def ^{:stratum 0} compile-all (resolve 'compile-bricks/compile-all))

(def ^{:stratum 0} stubbed-bb-compile
  "`bb compile`'s body with the commands it would run printed instead. It
   runs in its own process, since tasks/build.clj and the root build.clj
   share the namespace name `build`."
  (pr-str '(do (require '[babashka.process :as p] 'build)
               (with-redefs [p/sh (fn [_ & command] (println "RAN" (last command)) {:exit 0})]
                 (build/compile-all)))))

(defn- ^{:stratum 0} dev-source-dirs
  "The source directories on the development project's classpath, which
   takes a brick as a local dependency or as a path."
  []
  (let [{:keys [extra-deps extra-paths]} (get-in (edn/read-string (slurp "deps.edn")) [:aliases :dev])]
    (into (set extra-paths) (keep #(some-> % :local/root (str "/src"))) (vals extra-deps))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} source-dirs-test
  (testing "given a component, a base, development source, a resource-only brick and a project → the first three's source directories"
    (let [root (fs/create-temp-dir)]
      (run! #(fs/create-dirs (fs/path root %)) ["components/b/src" "components/a/resources" "bases/c/src" "development/src" "projects/d/src"])
      (is (= ["bases/c/src" "components/b/src" "development/src"] (source-dirs root)))))
  (testing "given this workspace → every source directory is on the development classpath"
    (let [dirs (source-dirs ".")]
      (is (seq dirs))
      (is (empty? (remove (dev-source-dirs) dirs))))))

(deftest ^{:stratum 1} compile-all-test
  (testing "given the workspace → compiles every source directory on the development classpath"
    (let [calls (atom [])]
      (with-redefs [b/delete (constantly nil)
                    b/create-basis identity
                    b/compile-clj #(swap! calls conj (select-keys % [:basis :src-dirs]))]
        (with-out-str (compile-all nil)))
      (is (= [{:basis {:aliases [:dev]} :src-dirs (source-dirs ".")}] @calls)))))

(deftest ^{:stratum 1} bb-compile-test
  (testing "given bb compile → the test runner is compiled, then the workspace's source"
    (let [{:keys [out err exit]} (p/sh "bb" "-e" stubbed-bb-compile)]
      (is (zero? exit) err)
      (is (= ["RAN compile-all" "RAN compile-bricks/compile-all"]
             (filterv #(str/starts-with? % "RAN") (str/split-lines out)))))))
