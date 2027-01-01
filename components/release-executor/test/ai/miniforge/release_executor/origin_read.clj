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
(ns ai.miniforge.release-executor.origin-read
  "Stand-ins for the read of origin's push target
   (`push-auth/origin-target-argv`), which runs before each push and
   ls-remote, on the host and in the sandbox."
  (:require
   [ai.miniforge.release-executor.push-auth :as push-auth]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} host-reply
  "git's reply on the host to that read for an origin at URL with no
   remote group."
  [url]
  {:exit 0 :out (str "remote.origin.url " url "\n") :err ""})

(defn ^{:stratum 0} sandbox-reply
  "The executor's reply in the sandbox to that read for an origin at URL
   with no remote group."
  [url]
  {:exit-code 0 :stdout (str "remote.origin.url " url) :stderr ""})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} answering
  "RUN, a `shell/run-bounded` stand-in, except that the read of origin's
   push target gets `host-reply` for URL."
  [url run]
  (fn [args opts]
    (if (= push-auth/origin-target-argv (vec args))
      (host-reply url)
      (run args opts))))
