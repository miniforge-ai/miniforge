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
(ns ai.miniforge.sandbox-http.listener
  "API surface class 2. Private local service endpoint."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.runtime-signing.interface :as signing]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.net StandardProtocolFamily UnixDomainSocketAddress)
   (java.nio.channels ServerSocketChannel)
   (java.nio.file Files LinkOption Path)
   (java.nio.file.attribute BasicFileAttributes PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} private-parent? [^Path path owner links]
  (let [dir (.getParent path)]
    (and dir (.isAbsolute path) (= path (.normalize path))
         (every? (fn [p]
                   (and (Files/isDirectory p links)
                        (or (= owner (Files/getOwner p links))
                            (zero? (Files/getAttribute p "unix:uid" links)))
                        (let [mode (Files/getAttribute p "unix:mode" links)]
                          (or (zero? (bit-and mode 8r022)) (bit-test mode 9)))))
                 (reverse (take-while some? (iterate #(.getParent ^Path %) dir))))
         (= dir (.toRealPath dir (make-array LinkOption 0)))
         (= owner (Files/getOwner dir links))
         (= "rwx------" (PosixFilePermissions/toString (Files/getPosixFilePermissions dir links))))))

(defn- ^{:stratum 0} socket-key [path owner links]
  (when (and (= owner (Files/getOwner path links))
             (= 1 (Files/getAttribute path "unix:nlink" links))
             (= 0xc000 (bit-and 0xf000 (Files/getAttribute path "unix:mode" links))))
    (.fileKey ^BasicFileAttributes (Files/readAttributes path BasicFileAttributes links))))

(defn- ^{:stratum 0} handle-failure! [throwable]
  (let [fatal (cleanup/fatal-cause throwable)]
    (cond
      (instance? Error fatal) (throw fatal)
      (instance? InterruptedException fatal) (.interrupt (Thread/currentThread)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} bind! [path owner links backlog serve!]
  (let [server (ServerSocketChannel/open StandardProtocolFamily/UNIX)
        bound (volatile! nil)
        result (volatile! nil)]
    (cleanup/finish!
     (fn []
       (try+
         (.bind server (UnixDomainSocketAddress/of ^Path path) (int backlog))
         (when-let [id (socket-key path owner links)]
           (vreset! bound id)
           (vreset! result (true? (serve! server))))
         ;; Preserve an interrupted drain even when closing fails fatally.
         (catch Object _ (handle-failure! (:throwable &throw-context)))))
     (fn []
       (.close server)
       (when-not (and @bound (private-parent? path owner links)
                      (= @bound (socket-key path owner links))
                      (Files/deleteIfExists path))
         (vreset! result nil))))
    (when (and @result (not (.isInterrupted (Thread/currentThread)))) true)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-bound!
  "Bind an unused absolute Unix socket in a private directory. The host
   must protect ancestors and ACLs, reserve the pathname and serialize
   changes until return. Drain workers synchronously in serve! and return
   true on success. Nil leaves shutdown or cleanup unconfirmed."
  [path backlog serve!]
  (try+
    (when (and (instance? Path path) (fn? serve!) (pos-int? backlog) (<= backlog Integer/MAX_VALUE)
               (not (.isInterrupted (Thread/currentThread))))
      (let [owner (signing/process-owner)
            links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])]
        (when (and (private-parent? path owner links) (Files/notExists path links))
          (bind! path owner links backlog serve!))))
    (catch Object _ (handle-failure! (:throwable &throw-context)))))
