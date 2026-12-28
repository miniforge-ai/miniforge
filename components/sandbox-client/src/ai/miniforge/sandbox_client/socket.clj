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
(ns ai.miniforge.sandbox-client.socket
  "One connection to the installed user's private local service."
  (:require [ai.miniforge.runtime-signing.interface :as signing])
  (:import
   (java.net StandardProtocolFamily UnixDomainSocketAddress)
   (java.nio.channels Channels SocketChannel)
   (java.nio.file Files LinkOption Path)
   (java.nio.file.attribute PosixFilePermissions)
   (java.util Arrays)
   (java.util.concurrent Executors TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} protected? [^Path directory owner links]
  ;; Check actual owners from the root down. A sticky shared ancestor
  ;; protects the entry of a trusted child against replacement.
  (and (Files/isDirectory directory links)
       (or (= owner (Files/getOwner directory links))
           (zero? (Files/getAttribute directory "unix:uid" links)))
       (let [mode (Files/getAttribute directory "unix:mode" links)]
         (or (zero? (bit-and mode 8r022)) (bit-test mode 9)))))

(defn- ^{:stratum 0} request-head [{:keys [method target headers body]}]
  (let [head (str method " " target " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n"
                  "Content-Length: " (alength ^bytes body) "\r\n"
                  (apply str (map (fn [[k v]] (str k ": " v "\r\n")) headers)) "\r\n")]
    (when (<= (count head) 8192) (.getBytes head "US-ASCII"))))

(defn- ^{:stratum 0} decode [limit ^bytes bytes]
  ;; Match the fixed first-party wire profile. A redirect, second reply
  ;; or noncanonical length cannot be treated as a new instruction.
  (let [prefix (String. bytes 0 (min 256 (alength bytes)) "ISO-8859-1")
        [head code width] (re-find #"\AHTTP/1\.1 ([1-5][0-9]{2}) \r\nConnection: close\r\nContent-Type: application/json\r\nCache-Control: no-store\r\nContent-Length: ([1-9][0-9]{0,9})\r\n\r\n" prefix)
        status (when code (parse-long code))
        size (- (alength bytes) (count head))]
    (when (and (#{200 202 400 401 403 404 406 409 410 413 415 422 503} status)
               (<= size limit) (= size (parse-long width)))
      {:status status :body (Arrays/copyOfRange bytes (int (count head)) (alength bytes))})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} address [^Path path]
  (let [links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])
        parent (.getParent path)
        owner (signing/process-owner)]
    (when (and parent (.isAbsolute path)
               (= path (.normalize path))
               (every? #(protected? % owner links)
                       (reverse (take-while some? (iterate #(.getParent ^Path %) parent))))
               (= parent (.toRealPath parent (make-array LinkOption 0)))
               (= owner (Files/getOwner parent links) (Files/getOwner path links))
               (= "rwx------" (PosixFilePermissions/toString (Files/getPosixFilePermissions parent links)))
               (= 1 (Files/getAttribute path "unix:nlink" links))
               (= 0xc000 (bit-and 0xf000 (Files/getAttribute path "unix:mode" links))))
      (UnixDomainSocketAddress/of path))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} exchange! [path ms limit request]
  (when-let [destination (address path)]
    (when-let [head (request-head request)]
      (with-open [channel (SocketChannel/open StandardProtocolFamily/UNIX)]
        (let [timer (Executors/newSingleThreadScheduledExecutor)
              start (System/nanoTime)
              active? #(and (not (.isInterrupted (Thread/currentThread)))
                            (< (- (System/nanoTime) start) (* ms 1000000)))]
          (try
            (.schedule timer ^Runnable (fn [] (.close channel)) (long ms) TimeUnit/MILLISECONDS)
            (.connect channel destination)
            (when (active?)
              (let [out (Channels/newOutputStream channel)]
                (.write out ^bytes head)
                (.write out ^bytes (:body request))
                (.shutdownOutput channel))
              (let [data (.readNBytes (Channels/newInputStream channel) (int (+ 257 limit)))]
                (when (active?) (decode limit data))))
            (finally (.shutdownNow timer))))))))
