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
(ns ai.miniforge.agent-environment-kubernetes.staging-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.boundary.staging :as staging]
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.runtime-signing.interface :as signing]
   [clojure.test :refer [deftest is]]
   [slingshot.slingshot :refer [try+]])
  (:import (java.nio.file Files LinkOption)
           (java.nio.file.attribute FileAttribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} exercise! [f]
  (let [dir (Files/createTempDirectory "worker-" (make-array FileAttribute 0))
        root (.getCanonicalFile (.toFile dir))]
    (cleanup/finish! #(f (.toPath root) (.getBytes "fixture" "UTF-8"))
                     #(doseq [item (reverse (file-seq root))] (Files/delete (.toPath item))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} refuse-unprotected-staging
  (exercise!
   (fn [root body]
     (let [called (atom false)
           invoke! #(staging/invoke! % body (fn [_] (reset! called true)))]
       (is (= root (staging/prepare! root)))
       (Files/setPosixFilePermissions root (PosixFilePermissions/fromString "rwxr-x---"))
       (doseq [bad [nil root (.resolve root "missing") (.resolve root "../")]]
         (is (nil? (staging/prepare! bad)))
         (is (cluster/unsent? (invoke! bad))))
       (is (false? @called))))))

(deftest ^{:stratum 1} remove-only-orphans
  (exercise!
   (fn [root body]
     (let [stale (.resolve root (str "mfs-transport-2147483647-" (random-uuid) ".json"))
           other (.resolve root "mfs-transport-2147483647-other.json")
           seen (atom nil)
           run! (fn [file]
                  (reset! seen file)
                  (is (= root (.getParent file)))
                  (is (= "fixture" (slurp (.toFile file))))
                  (is (= (PosixFilePermissions/fromString "rw-------")
                         (Files/getPosixFilePermissions file (make-array LinkOption 0))))
                  (is (= root (staging/prepare! root)))
                  (is (.isFile (.toFile file)))
                  :ran)]
       (doseq [file [stale other]] (spit (.toFile file) "old"))
       (is (= :ran (staging/invoke! root body run!)))
       (is (some? @seen))
       (is (not (.exists (.toFile stale))))
       (is (= [(.toFile other)] (seq (.listFiles (.toFile root)))))
       (is (thrown-with-msg? java.io.IOException #"after start"
                             (staging/invoke! root body (fn [_] (throw (java.io.IOException. "after start"))))))
       (is (= [(.toFile other)] (seq (.listFiles (.toFile root)))))))))

(deftest ^{:stratum 1} preserve-the-runner-failure-if-cleanup-also-fails
  (exercise!
   (fn [root body]
     (let [failure (java.io.IOException. "lost reply")
           fail! (fn [file]
                   (Files/delete file)
                   (Files/createDirectory file (make-array FileAttribute 0))
                   (spit (.toFile (.resolve file "child")) "fixture")
                   (throw failure))
           result (try+ (staging/invoke! root body fail!) (catch java.io.IOException e e))]
       (is (identical? failure result))
       (is (= 1 (count (.getSuppressed failure))))))))

(deftest ^{:stratum 1} require-the-os-owner-even-with-an-overridden-user-name
  (exercise!
   (fn [root _]
     (let [prior (System/getProperty "user.name")]
       (try+
         (System/setProperty "user.name" "different-local-account")
         (is (= root (staging/prepare! root)))
         (finally (if prior (System/setProperty "user.name" prior) (System/clearProperty "user.name"))))
       (with-redefs [signing/process-owner (constantly nil)]
         (is (nil? (staging/prepare! root))))))))

(deftest ^{:stratum 1} refuse-wrapped-io-during-the-sweep
  (exercise!
   (fn [root body]
     (let [entry (.resolve root "mfs-transport-old.json")
           failure (RuntimeException. (java.io.IOException. "iteration failed"))
           inspect! (fn [_] (throw failure))
           called (atom false)
           invoke! #(staging/invoke! root body (fn [_] (reset! called true)))]
       (spit (.toFile entry) "old")
       (with-redefs-fn {#'staging/orphan? inspect!}
         (fn []
           (is (nil? (staging/prepare! root)))
           (is (cluster/unsent? (invoke!)))))
       (is (false? @called))
       (is (= [(.toFile entry)] (seq (.listFiles (.toFile root)))))
       (is (identical? failure (try+ (staging/invoke! root body inspect!) (catch RuntimeException e e))))))))

(comment (remove-only-orphans))
