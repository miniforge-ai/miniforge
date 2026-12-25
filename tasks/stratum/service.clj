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
  (:require [stratum.lifecycle :as lifecycle]
            [stratum.policy :as policy]
            [stratum.server :as server]
            [stratum.wire :as wire])
  (:import [java.net StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio.channels ServerSocketChannel]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} serve! [socket-path classpath ready!]
  (let [timeout (:stratum/tool-timeout-ms @policy/settings)]
    (with-open [listener (ServerSocketChannel/open StandardProtocolFamily/UNIX)]
      (.bind listener (UnixDomainSocketAddress/of (str socket-path)))
      (ready!)
      (while (.isOpen listener)
        (with-open [socket (.accept listener)]
          (lifecycle/within! timeout #(server/respond! socket classpath)))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} listen!
  "Serve the named Unix socket using a fixed local classpath until the task stops."
  [[socket-path classpath & extra]]
  (wire/check! (and socket-path classpath (empty? extra)) :stratum/invalid-arguments)
  (serve! socket-path classpath (constantly nil)))
