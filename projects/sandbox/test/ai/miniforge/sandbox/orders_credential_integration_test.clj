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
(ns ai.miniforge.sandbox.orders-credential-integration-test
  (:require
   [ai.miniforge.file-durability.interface :as disk]
   [ai.miniforge.sandbox-http.orders-credential :as credential]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.file Files LinkOption Path)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.security MessageDigest)
   (java.util HexFormat)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} scope []
  {:tenant (random-uuid) :operation (random-uuid) :target (random-uuid)
   :run (random-uuid) :environment (random-uuid) :generation 1})

(defn- ^{:stratum 0} digest [^String proof]
  (.formatHex (HexFormat/of) (.digest (MessageDigest/getInstance "SHA-256") (.getBytes proof "US-ASCII"))))

(defn- ^{:stratum 0} isolated! [check!]
  (let [dir (Files/createTempDirectory "orders-private-" (make-array FileAttribute 0))
        root (.toRealPath dir (make-array LinkOption 0))]
    (try
      (check! root)
      (finally
        (with-open [paths (Files/list root)]
          (doseq [p (iterator-seq (.iterator paths))] (Files/delete p)))
        (Files/delete root)))))

(defn- ^{:stratum 0} record-mode! [mode write! file data]
  (reset! mode (Files/getPosixFilePermissions (.toPath file) (make-array LinkOption 0)))
  (write! file data))

(defn- ^{:stratum 0} expose! [path confirm! file]
  (Files/setPosixFilePermissions path (PosixFilePermissions/fromString "rw-r-----"))
  (confirm! file))

(defn- ^{:stratum 0} check-alias! [root path alias id use!]
  (Files/move path alias (make-array java.nio.file.CopyOption 0))
  (is (nil? (use!)))
  (Files/createSymbolicLink path alias (make-array FileAttribute 0))
  (is (nil? (use!)))
  (is (nil? (credential/issue! root id)))
  (Files/delete path)
  (Files/move alias path (make-array java.nio.file.CopyOption 0))
  (spit (.toFile path) "0" :append true)
  (is (nil? (use!))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-pair! [root]
  (let [original (scope)
        clone (scope)
        first-pin (credential/issue! root original)
        second-pin (credential/issue! root clone)
        read! #(credential/invoke! root %1 %2 digest)]
    (is (string? first-pin))
    (is (string? second-pin))
    (is (not= first-pin second-pin))
    (is (nil? (credential/issue! root original)))
    (is (= first-pin (read! original first-pin)))
    (is (= second-pin (read! clone second-pin)))
    (is (nil? (read! original second-pin)))
    (is (nil? (read! clone first-pin)))
    (doseq [k (keys original)]
      (let [changed (assoc original k (if (= k :generation) 2 (random-uuid)))]
        (is (nil? (read! changed first-pin)))))
    (is (nil? (credential/invoke! root original first-pin (fn [_] (throw (Exception. "private"))))))
    (is (thrown? AssertionError
                 (credential/invoke! root original first-pin (fn [_] (throw (AssertionError. "fatal"))))))))

(defn- ^{:stratum 1} check-first-write! [^Path root]
  (let [id (scope)
        write! disk/write-temporary-bytes!
        mode (atom nil)
        observe! (partial record-mode! mode write!)]
    (Files/setPosixFilePermissions root (PosixFilePermissions/fromString "rwxr-x---"))
    (is (nil? (credential/issue! root id)))
    (is (empty? (.listFiles (.toFile root))))
    (Files/setPosixFilePermissions root (PosixFilePermissions/fromString "rwx------"))
    (with-redefs [disk/write-temporary-bytes! observe!]
      (is (string? (credential/issue! root id))))
    (is (= (PosixFilePermissions/fromString "rw-------") @mode))))

(defn- ^{:stratum 1} check-files! [^Path root]
  (let [id (scope)
        pin (credential/issue! root id)
        path (.toPath (first (.listFiles (.toFile root))))
        alias (.resolve root "alias")
        use! #(credential/invoke! root id pin (constantly :sent))]
    (is (= :sent (use!)))
    (let [confirm! disk/confirm!
          open! (partial expose! path confirm!)]
      (with-redefs [disk/confirm! open!]
        (is (nil? (use!))))
      (Files/setPosixFilePermissions path (PosixFilePermissions/fromString "rw-------")))
    (Files/createLink alias path)
    (is (nil? (use!)))
    (Files/delete alias)
    (Files/setPosixFilePermissions path (PosixFilePermissions/fromString "rw-r-----"))
    (is (nil? (use!)))
    (Files/setPosixFilePermissions path (PosixFilePermissions/fromString "rw-------"))
    (is (= :sent (use!)))
    (Files/setPosixFilePermissions root (PosixFilePermissions/fromString "rwxr-x---"))
    (is (nil? (use!)))
    (is (nil? (credential/issue! root (scope))))
    (Files/setPosixFilePermissions root (PosixFilePermissions/fromString "rwx------"))
    (is (= :sent (use!)))
    (check-alias! root path alias id use!)))

(defn- ^{:stratum 1} check-publication! [root]
  (let [id (scope)]
    (doseq [bad [nil {} (sorted-map "x" 1) (assoc id :generation 2) (assoc id :run "../")
                 (assoc id :extra true)]]
      (is (nil? (credential/issue! root bad))))
    (with-redefs [disk/confirm! (constantly nil)]
      (is (nil? (credential/issue! root id))))
    (is (nil? (credential/issue! root id)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-reopen-only-the-approved-installation
  (isolated!
   check-pair!))

(deftest ^{:stratum 2} test-private-before-first-write
  (isolated!
   check-first-write!))

(deftest ^{:stratum 2} test-withhold-on-unsafe-files
  (isolated!
   check-files!))

(deftest ^{:stratum 2} test-fail-closed-on-uncertain-publication
  (isolated!
   check-publication!))

(comment (test-reopen-only-the-approved-installation))
