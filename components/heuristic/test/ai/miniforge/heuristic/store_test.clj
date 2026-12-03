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

(ns ai.miniforge.heuristic.store-test
  "Tests for the local file heuristic store."
  (:require
   [clojure.test :refer [deftest is testing]]
   [clojure.java.io :as io]
   [ai.miniforge.heuristic.store :as store])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

(defn- temp-dir []
  (str (Files/createTempDirectory "heuristic-store-test" (make-array FileAttribute 0))))

(deftest put-value-round-trips-and-overwrites-test
  (let [dir (temp-dir)
        s   (store/create-local-store {:path dir})]
    (testing "a stored value reads back"
      (is (true? (store/put-value s "prompt/a/1.0.0" {:v 1})))
      (is (= {:v 1} (store/get-value s "prompt/a/1.0.0"))))
    (testing "overwrite replaces the value"
      (store/put-value s "prompt/a/1.0.0" {:v 2})
      (is (= {:v 2} (store/get-value s "prompt/a/1.0.0"))))
    (testing "no temp files are left behind and keys list cleanly"
      (is (= ["prompt/a/1.0.0"] (vec (store/list-keys s))))
      (is (= 1 (count (.listFiles (io/file dir))))))))
