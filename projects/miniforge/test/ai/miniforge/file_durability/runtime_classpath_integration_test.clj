;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.runtime-classpath-integration-test
  (:require [ai.miniforge.file-durability.boundary.probe-runtime :as runtime]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} classpath-cases []
  (let [separator File/pathSeparator
        cwd (System/getProperty "user.dir")
        classes (str (File. cwd "classes"))
        more (str (File. cwd "more"))]
    [[(str "classes" separator) [classes cwd]]
     [(str "classes" separator separator) [classes cwd cwd]]
     [(str separator "classes" separator) [cwd classes cwd]]
     ["" [cwd]]
     [(str "classes" separator separator "more") [classes cwd more]]
     [(str separator "classes") [cwd classes]]]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-empty-classpath-entries-retain-the-original-current-directory
  (doseq [[text expected] (classpath-cases)]
    (is (= (str/join File/pathSeparator expected) (runtime/absolute-classpath text)))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.runtime-classpath-integration-test))
