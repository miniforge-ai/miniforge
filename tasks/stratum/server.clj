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
(ns stratum.server
  "The offline service receives file contents. Only its operator chooses the tool."
  (:require [babashka.fs :as fs]
            [stratum.lifecycle :as lifecycle]
            [stratum.policy :as policy]
            [stratum.wire :as wire]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} findings [out]
  ;; Do not pass through tool logs or source excerpts.
  (let [diagnostic #"(?m)^([0-9]+)\.clj:([0-9]+):([0-9]+): (SL[0-9]+)\b"]
    (mapv #(subvec % 1) (re-seq diagnostic out))))

(defn- ^{:stratum 0} tool-command [classpath fix? names]
  (let [binary (str (fs/which "bb"))
        command (into [binary "-cp" classpath] policy/entry)]
    (into (cond-> command fix? (conj policy/fix-flag)) names)))

(defn- ^{:stratum 0} options [directory]
  {:dir directory
   :env {"HOME" directory}
   :out :string
   :err :string})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} inspect! [classpath [fix? contents]]
  (fs/with-temp-dir [root {}]
    (let [names (mapv #(str % ".clj") (range (count contents)))
          files (mapv #(fs/file root %) names)
          command (tool-command classpath fix? names)]
      (doseq [[file body] (map vector files contents)] (spit file body :encoding (.name java.nio.charset.StandardCharsets/UTF_8)))
      (let [{:keys [exit out]} (lifecycle/execute! (options (str root)) command)
            fixed (when (and fix? (#{0 1} exit)) (mapv #(slurp % :encoding (.name java.nio.charset.StandardCharsets/UTF_8)) files))]
        [exit (findings out) fixed]))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} respond! [socket classpath]
  (let [request (wire/request! (wire/receive! socket))]
    (wire/send! socket (inspect! classpath request))))
