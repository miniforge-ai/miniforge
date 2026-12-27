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
(ns ai.miniforge.sandbox-http.listener-test
  (:require
   [ai.miniforge.sandbox-http.listener :as listener]
   [ai.miniforge.sandbox-http.operator-test :as fixture]
   [clojure.test :refer [deftest is]])
  (:import
   (java.net UnixDomainSocketAddress)
   (java.nio.channels SocketChannel)
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} endpoint! [check!]
  (let [dir (.toRealPath (Files/createTempDirectory "s" (fixture/permissions "rwx------")) (make-array LinkOption 0))
        path (.resolve dir "local")]
    (try
      (check! path)
      (finally (Files/deleteIfExists path) (Files/deleteIfExists dir)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} bind-connect-drain-and-reopen
  (endpoint!
   (fn [path]
     (let [addr (UnixDomainSocketAddress/of path)
           servers (atom [])
           serve! (fn [server]
                    (swap! servers conj server)
                    (is (= addr (.getLocalAddress server)))
                    (with-open [client (SocketChannel/open addr)
                                peer (.accept server)]
                      (is (.isConnected client))
                      (is (= addr (.getLocalAddress peer))))
                    true)]
       (dotimes [_ 2]
         (is (true? (listener/run-bound! path 2 serve!)))
         (is (Files/notExists path (make-array LinkOption 0))))
       (is (= 2 (count @servers)))
       (is (not-any? #(.isOpen %) @servers))))))

(deftest ^{:stratum 1} refuse-existing-or-unsafe-path
  (endpoint!
   (fn [path]
     (let [dir (.getParent path)
           called (atom false)
           run! #(listener/run-bound! %1 %2 (fn [_] (reset! called true)))]
       (spit (.toFile path) "existing")
       (is (nil? (run! path 1)))
       (is (= "existing" (slurp (.toFile path))))
       (Files/delete path)
       (doseq [bad [0 -1 nil 1.0 2147483648]]
         (is (nil? (run! path bad))))
       (is (nil? (run! (.resolve dir "./local") 1)))
       (Files/setPosixFilePermissions dir (PosixFilePermissions/fromString "rwxr-x---"))
       (is (nil? (run! path 1)))
       (is (false? @called))))))

(deftest ^{:stratum 1} keep-replacement-on-shutdown
  (endpoint!
   (fn [path]
     (let [replace! (fn [_] (Files/delete path) (spit (.toFile path) "replacement") true)]
       (is (nil? (listener/run-bound! path 2 replace!)))
       (is (= "replacement" (when (Files/exists path (make-array LinkOption 0)) (slurp (.toFile path)))))))))

(deftest ^{:stratum 1} unwind-after-failure
  (endpoint!
   (fn [path]
     (doseq [failure [:fault :interrupt :fatal]]
       (let [serve! (fn [_] (case failure
                              :fault (throw (java.io.IOException. "private"))
                              :interrupt (throw (InterruptedException.))
                              :fatal (throw (AssertionError. "fatal"))))
             run! #(listener/run-bound! path 1 serve!)]
         (case failure
           :fatal (is (thrown? AssertionError (run!)))
           :interrupt (let [result (run!) interrupted? (Thread/interrupted)]
                        (is interrupted?)
                        (is (nil? result)))
           :fault (is (nil? (run!))))
         (is (Files/notExists path (make-array LinkOption 0))))))))

(deftest ^{:stratum 1} interrupted-worker-cannot-confirm-drain
  (endpoint!
   (fn [path]
     (let [service (fn [_] (.interrupt (Thread/currentThread)) true)
           result (listener/run-bound! path 1 service)
           interrupted? (Thread/interrupted)]
       (is interrupted?)
       (is (nil? result))
       (is (Files/notExists path (make-array LinkOption 0)))))))

(deftest ^{:stratum 1} refuse-a-replaceable-parent-or-alias
  (endpoint!
   (fn [path]
     (let [dir (.getParent path)
           inner (Files/createDirectory path (fixture/permissions "rwx------"))
           link (.resolve dir "alias")
           serve! (fn [_] (is false "Unexpected bind"))]
       (try
         (Files/createSymbolicLink link inner (make-array java.nio.file.attribute.FileAttribute 0))
         (is (nil? (listener/run-bound! (.resolve link "s") 1 serve!)))
         (Files/setPosixFilePermissions dir (PosixFilePermissions/fromString "rwxrwx---"))
         (is (nil? (listener/run-bound! (.resolve inner "s") 1 serve!)))
         (finally (Files/deleteIfExists link)))))))

(deftest ^{:stratum 1} drain-propagates-wrapped-fatal-causes
  (endpoint!
   (fn [path]
     (let [run! (fn [cause]
                  (listener/run-bound! path 1 (fn [_] (throw (java.util.concurrent.ExecutionException. cause)))))]
       (is (thrown-with-msg? AssertionError #"worker" (run! (AssertionError. "worker"))))
       (let [result (run! (InterruptedException.))
             interrupted? (Thread/interrupted)]
         (is interrupted?)
         (is (nil? result)))
       (is (nil? (run! (java.io.IOException. "ordinary"))))
       (is (Files/notExists path (make-array LinkOption 0)))))))

(deftest ^{:stratum 1} drain-interruption-survives-fatal-cleanup
  (endpoint!
   (fn [path]
     (let [key! @#'listener/socket-key
           closing? (atom false)
           check! (fn [& args]
                    (if @closing? (throw (AssertionError. "cleanup")) (apply key! args)))
           drain! (fn [_] (reset! closing? true) (throw (InterruptedException.)))
           result (try
                    (with-redefs-fn {#'listener/socket-key check!} #(listener/run-bound! path 1 drain!))
                    (catch AssertionError failure (.getMessage failure)))
           interrupted? (Thread/interrupted)]
       (is (= "cleanup" result))
       (is interrupted?)))))
