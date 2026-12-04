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
(ns ai.miniforge.heuristic.store-test
  "Tests for the local file heuristic store."
  (:require
   [clojure.test :refer [deftest is testing]]
   [clojure.java.io :as io]
   [ai.miniforge.heuristic.store :as store])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private heuristic-key "prompt/a/1.0.0")

(def ^{:stratum 0} ^:private partial-write-chars
  "Characters an injected failing write emits before it throws."
  2)

(defn- ^{:stratum 0} with-temp-store
  "Call f with a local store and its directory, then delete the directory."
  [f]
  (let [dir (str (Files/createTempDirectory "heuristic-store-test" (make-array FileAttribute 0)))]
    (try
      (f (store/create-local-store {:path dir}) dir)
      (finally
        (doseq [file (reverse (file-seq (io/file dir)))]
          (.delete ^java.io.File file))))))

(defn- ^{:stratum 0} file-count [dir]
  (count (.listFiles (io/file dir))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} put-value-round-trips-and-overwrites-test
  (with-temp-store
    (fn [s dir]
      (testing "a stored value reads back"
        (is (true? (store/put-value s heuristic-key {:v 1})))
        (is (= {:v 1} (store/get-value s heuristic-key))))
      (testing "overwrite replaces the value"
        (store/put-value s heuristic-key {:v 2})
        (is (= {:v 2} (store/get-value s heuristic-key))))
      (testing "no temp files are left behind and keys list cleanly"
        (is (= [heuristic-key] (vec (store/list-keys s))))
        (is (= 1 (file-count dir)))))))

(deftest ^{:stratum 1} failed-overwrite-keeps-previous-value-test
  (with-temp-store
    (fn [s dir]
      (let [real-spit spit]
        (store/put-value s heuristic-key {:v 1})
        (testing "a write that fails after partial output propagates the failure"
          (with-redefs [spit (fn [f content & opts]
                               (apply real-spit f (subs content 0 partial-write-chars) opts)
                               (throw (ex-info "disk full" {})))]
            (is (thrown? clojure.lang.ExceptionInfo
                         (store/put-value s heuristic-key {:v 2})))))
        (testing "the previous value is intact and the temp file is removed"
          (is (= {:v 1} (store/get-value s heuristic-key)))
          (is (= 1 (file-count dir))))))))
