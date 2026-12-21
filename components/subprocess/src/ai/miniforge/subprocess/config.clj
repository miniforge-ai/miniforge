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
(ns ai.miniforge.subprocess.config
  "Capture limits, read from config/subprocess/capture.edn, and the
   group-stop ownership margin and ps listing timeout, read from
   config/subprocess/termination.edn."
  (:require
   [ai.miniforge.config.interface :as config]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-max-captured-bytes
  "Limit used when config/subprocess/capture.edn leaves the key out:
   64 MiB, the value that file ships with."
  (* 64 1024 1024))

(def ^{:stratum 0} capture-config-path
  "Classpath resource holding the capture limits."
  "config/subprocess/capture.edn")

(def ^{:stratum 0} CaptureConfig
  "A limit is a positive byte count a ByteArrayOutputStream can hold."
  [:map [:subprocess/max-captured-bytes [:int {:min 1 :max Integer/MAX_VALUE}]]])

(def ^{:stratum 0} default-ownership-margin-ms
  "Margin used when config/subprocess/termination.edn leaves the key out:
   2 s, the value that file ships with."
  2000)

(def ^{:stratum 0} default-listing-timeout-ms
  "Listing timeout used when config/subprocess/termination.edn leaves the
   key out: 10 s, the value that file ships with."
  10000)

(def ^{:stratum 0} termination-config-path
  "Classpath resource holding the group-stop ownership margin and the ps
   listing timeout."
  "config/subprocess/termination.edn")

(def ^{:stratum 0} TerminationConfig
  "The margin is a whole number of milliseconds, at least 1000: a start
   time the JDK reads on Linux can be off by up to about a second, so a
   smaller margin would let a process started after the exit read as
   started before it. It is at most 5000: `recorded/stop-recorded!` takes a
   process whose start time is within the margin of the recorded one as
   that process, and a larger margin leaves more time for its pid to be
   given to another. The listing timeout is a positive whole number of
   milliseconds."
  [:map
   [:subprocess/ownership-margin-ms [:int {:min 1000 :max 5000}]]
   [:subprocess/listing-timeout-ms [:int {:min 1}]]])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} load-capture-config
  "The shipped config over the defaults. A missing or malformed file, or a
   value that fails `CaptureConfig`, throws, so a bad limit stops startup
   instead of reaching a capture."
  []
  (->> (config/load-config-resource capture-config-path)
       (merge {:subprocess/max-captured-bytes default-max-captured-bytes})
       (m/coerce CaptureConfig)))

(defn- ^{:stratum 1} load-termination-config
  "The shipped termination config over the defaults; a missing or
   malformed file, or a value that fails `TerminationConfig`, throws, as
   in `load-capture-config`."
  []
  (->> (config/load-config-resource termination-config-path)
       (merge {:subprocess/ownership-margin-ms default-ownership-margin-ms
               :subprocess/listing-timeout-ms   default-listing-timeout-ms})
       (m/coerce TerminationConfig)))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} max-captured-bytes
  (get (load-capture-config) :subprocess/max-captured-bytes))

(def ^{:stratum 2} ownership-margin-ms
  "How long before an exited leader's :exited a group member must have
   started to show the group is the leader's (`termination/stop-group!`),
   and how far apart two start times read for one pid may be to be of one
   process (`recorded/same-start?`): on Linux a start time read by the JDK
   can be off by up to about 1 s."
  (get (load-termination-config) :subprocess/ownership-margin-ms))

(def ^{:stratum 2} listing-timeout-ms
  "How long one ps listing of the process groups or sessions may take
   (`termination/process-groups`, `termination/process-sessions`)."
  (get (load-termination-config) :subprocess/listing-timeout-ms))

;------------------------------------------------------------------------------ Rich Comment
(comment
  max-captured-bytes
  ownership-margin-ms
  listing-timeout-ms
  :leave-this-here)
