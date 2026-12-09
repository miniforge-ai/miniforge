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
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [ai.miniforge.heuristic.store :as store])
  (:import
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private heuristic-key "prompt/a/1.0.0")

(def ^{:stratum 0} ^:private shared-mode
  "POSIX mode that differs from a freshly created temp file (owner-only), so
   an overwrite that drops the entry's mode is detectable."
  "rw-r-----")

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

(defn- ^{:stratum 0} posix-dir?
  "True when dir is on a filesystem with POSIX permissions and symlinks; the
   permission and symlink tests are skipped elsewhere (for example NTFS)."
  [dir]
  (.supportsFileAttributeView (Files/getFileStore (.toPath (io/file dir))) "posix"))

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

(deftest ^{:stratum 1} overwrite-preserves-permissions-test
  (with-temp-store
    (fn [s dir]
      (when (posix-dir? dir)
        (store/put-value s heuristic-key {:v 1})
        (let [path (.toPath (io/file dir (str (store/key->filename heuristic-key) ".edn")))]
          (Files/setPosixFilePermissions path (PosixFilePermissions/fromString shared-mode))
          (store/put-value s heuristic-key {:v 2})
          (testing "an entry keeps its mode after overwrite"
            (is (= shared-mode
                   (PosixFilePermissions/toString
                    (Files/getPosixFilePermissions path (make-array LinkOption 0)))))))))))

(deftest ^{:stratum 1} overwrite-follows-a-symlinked-entry-test
  (with-temp-store
    (fn [s dir]
      (with-temp-store
        (fn [_ real-dir]
          (when (posix-dir? dir)
            (let [real (io/file real-dir "real.edn")
                  link (.toPath (io/file dir (str (store/key->filename heuristic-key) ".edn")))]
              (spit real (pr-str {:v 0}))
              (Files/createSymbolicLink link (.toPath real) (make-array FileAttribute 0))
              (store/put-value s heuristic-key {:v 3})
              (testing "the link survives and the file it points at is updated"
                (is (Files/isSymbolicLink link))
                (is (= {:v 3} (edn/read-string (slurp real))))))))))))
