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
  (:require [clojure.test :refer [deftest is testing]]))

(load-file "tasks/resource_collisions.clj")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource-roots (resolve 'resource-collisions/resource-roots))

(def ^{:stratum 0} shipped-paths (resolve 'resource-collisions/shipped-paths))

(def ^{:stratum 0} findings (resolve 'resource-collisions/findings))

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

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} resource-roots-are-the-dev-classpath-resources-dirs-test
  (testing "given :paths, a :dev alias and a :test alias → the distinct resources dirs of the first two"
    (is (= ["resources" a b]
           (resource-roots {:paths ["src" "resources"]
                            :aliases {:dev  {:extra-paths [a a-src b a]}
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
