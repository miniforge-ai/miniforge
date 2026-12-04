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
(ns resource-collisions-test
  "Pins `resource-collisions`: which resources directories it reads from
   deps.edn, how it maps tracked files to resource paths, and when a
   duplicate path fails the check."
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(load-file "tasks/resource_collisions.clj")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource-roots (resolve 'resource-collisions/resource-roots))

(def ^{:stratum 0} shipped-paths (resolve 'resource-collisions/shipped-paths))

(def ^{:stratum 0} findings (resolve 'resource-collisions/findings))

(def ^{:stratum 0} check-all! (resolve 'resource-collisions/check-all!))

(def ^{:stratum 0} ^:private a "components/a/resources")

(def ^{:stratum 0} ^:private b "components/b/resources")

(def ^{:stratum 0} ^:private c "components/c/resources")

(def ^{:stratum 0} ^:private a-src
  "A source directory on the classpath: not a resources directory."
  "components/a/src")

(defn ^{:stratum 0} ^:private finding
  "A finding as `findings` reports it."
  [kind path roots]
  {:finding kind :path path :roots roots})

(defn ^{:stratum 0} ^:private write-file!
  [root path content]
  (let [f (io/file root path)]
    (io/make-parents f)
    (spit f content)))

(defn ^{:stratum 0} ^:private delete-tree!
  [f]
  (doseq [child (reverse (file-seq (io/file f)))]
    (.delete child)))

(defn ^{:stratum 0} ^:private git-index!
  "Run `git init` and `git add -A` in `dir` without the caller's GIT_*
   variables, so a hook's GIT_DIR cannot aim them at this checkout."
  [dir]
  (let [env (into {} (remove (fn [[k _]] (str/starts-with? k "GIT_"))) (System/getenv))]
    (doseq [args [["init" "-q"] ["add" "-A"]]]
      (let [{:keys [exit err]} (apply shell/sh "git" (concat args [:dir (str dir) :env env]))]
        (when-not (zero? exit)
          (throw (ex-info "git fixture command failed" {:args args :err err})))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} ^:private check-output
  "[exit output] of `check-all!` over a scratch git repo: a deps.edn whose
   :dev alias lists `a`, `b` and `a-src`, plus `files` (path -> content)
   in the index and `untracked` files written after it. No duplicate is
   allowed unless `opts` says otherwise."
  [files untracked opts]
  (let [dir (.toFile (java.nio.file.Files/createTempDirectory
                      "resource-collisions" (make-array java.nio.file.attribute.FileAttribute 0)))
        deps (pr-str {:aliases {:dev {:extra-paths [a b a-src]}}})
        args (merge {:repo-root (str dir) :allowed {}} opts)
        out (java.io.StringWriter.)]
    (try
      (run! (fn [[path content]] (write-file! dir path content)) (assoc files "deps.edn" deps))
      (git-index! dir)
      (run! (fn [[path content]] (write-file! dir path content)) untracked)
      [(binding [*out* out] (check-all! args)) (str out)]
      (finally (delete-tree! dir)))))

(deftest ^{:stratum 1} resource-roots-are-the-dev-classpath-resources-dirs-test
  (testing "given :paths, a :dev alias and a :test alias → the distinct resources dirs of the first two, as git writes them"
    (is (= ["resources" a b]
           (resource-roots {:paths ["src" "resources"]
                            :aliases {:dev  {:extra-paths [a a-src (str "./" b "/") a]}
                                      :test {:extra-paths [c]}}})))))

(deftest ^{:stratum 1} shipped-paths-maps-files-under-each-root-test
  (testing "given files in, beside and outside the roots → only files inside a root, by relative path"
    (is (= {"config/x.edn" #{a b} "y.edn" #{a}}
           (shipped-paths [a b] [(str a "/config/x.edn") (str b "/config/x.edn") (str a "/y.edn")
                                 (str a-src "/config/x.edn")
                                 (str a "-extra/config/x.edn")])))))

(deftest ^{:stratum 1} findings-test
  (let [shipped {"x.edn" #{a b} "y.edn" #{a}}]
    (testing "given an unpinned duplicate → a collision"
      (is (= [(finding :collision "x.edn" #{a b})]
             (findings shipped {}))))
    (testing "given a duplicate pinned to exactly its roots → nothing"
      (is (empty? (findings shipped {"x.edn" #{a b}}))))
    (testing "given a further root shipping a pinned path → a collision"
      (is (= [(finding :collision "x.edn" #{a b c})]
             (findings (assoc shipped "x.edn" #{a b c}) {"x.edn" #{a b}})))))
  (testing "given pins on paths no longer shipped twice → each pin is stale"
    (is (= [(finding :stale-allowance "x.edn" #{a b})
            (finding :stale-allowance "z.edn" #{a c})]
           (findings {"x.edn" #{a}} {"x.edn" #{a b} "z.edn" #{a c}})))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} check-all-reads-the-tracked-files-test
  (testing "given two resources dirs tracking one path → exit 1 naming both"
    (let [[exit out] (check-output {(str a "/config/x.edn") "{}" (str b "/config/x.edn") "{}"} {} {})]
      (is (= 1 exit))
      (is (str/includes? out (str "config/x.edn is shipped by " a ", " b)))))
  (testing "given distinct paths and a copy under a source dir → exit 0"
    (let [[exit out] (check-output {(str a "/config/x.edn") "{}" (str b "/config/y.edn") "{}"
                                    (str a-src "/config/y.edn") "{}"}
                                   {}
                                   {})]
      (is (= 0 exit))
      (is (str/includes? out "by two of 2 resources directories"))))
  (testing "given an untracked copy of a tracked resource → exit 0, untracked files do not count"
    (let [[exit _] (check-output {(str a "/config/x.edn") "{}"} {(str b "/config/x.edn") "{}"} {})]
      (is (= 0 exit))))
  (testing "given a classpath with no resources directory → exit 1, not a check of nothing"
    (let [no-roots {:aliases {:dev {:extra-paths [a-src]}}}
          [exit out] (check-output {"no-roots.edn" (pr-str no-roots)} {} {:deps-edn-path "no-roots.edn"})]
      (is (= 1 exit))
      (is (str/includes? out "no resources directory")))))
