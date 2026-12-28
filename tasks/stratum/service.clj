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
(ns stratum.service
  "An interrupted listener closes the active request before releasing its socket."
  (:require [babashka.fs :as fs]
            [stratum.lifecycle :as lifecycle]
            [stratum.policy :as policy]
            [stratum.server :as server]
            [stratum.wire :as wire])
  (:import [java.net StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio.channels ServerSocketChannel]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} socket-key [path]
  (try
    (let [keys "basic:fileKey,isOther,creationTime"
          attrs (fs/read-attributes path keys {:nofollow-links true})]
      (when (and (:isOther attrs) (:fileKey attrs)) attrs))
    (catch java.nio.file.NoSuchFileException _ nil)))

(defn- ^{:stratum 0} accept! [^ServerSocketChannel listener tool ready!]
  (let [timeout (:stratum/tool-timeout-ms @policy/settings)]
    (ready!)
    (while (.isOpen listener)
      (with-open [socket (.accept listener)]
        (lifecycle/within! timeout #(server/respond! socket tool))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} release! [^ServerSocketChannel listener path owner]
  (locking listener
    (.close listener)
    (when (and owner (= owner (socket-key path)))
      (fs/delete-if-exists path))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} serve!
  "Serve the named Unix socket with the startup tool until the task stops."
  [[socket-path & extra] tool ready!]
  (wire/check! (and socket-path tool (empty? extra)) :stratum/invalid-arguments)
  (with-open [listener (ServerSocketChannel/open StandardProtocolFamily/UNIX)]
    (.bind listener (UnixDomainSocketAddress/of (str socket-path)))
    (let [owner (socket-key socket-path)
          runtime (Runtime/getRuntime)
          cleanup (partial release! listener socket-path owner)
          hook (Thread. ^Runnable cleanup)]
      (.addShutdownHook runtime hook)
      (try
        (accept! listener tool ready!)
        (finally
          (cleanup)
          (try (.removeShutdownHook runtime hook) (catch IllegalStateException _ nil)))))))
