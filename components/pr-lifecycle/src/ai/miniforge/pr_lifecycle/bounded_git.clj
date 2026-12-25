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
(ns ai.miniforge.pr-lifecycle.bounded-git
  "The fix path's local git calls, each under a deadline. Every one reads
   or writes a few objects, index entries or config values, but the
   repository's config, a file it includes, an index or an object file can
   be a FIFO no process writes, and git then waits with no end. The
   deadline ends such a call, killing git and what it started, and the
   step that made it fails, so the fix is refused. An interrupt ends it
   the same way, and the thread's interrupt flag stays set."
  (:require
   [ai.miniforge.release-executor.interface :as release]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} timeout-ms
  "Deadline for one local git call on the fix path. Such a call takes
   milliseconds; a minute leaves room for a loaded machine and a large
   file, and still ends a blocked read. A commit that a signing program
   signs (commit.gpgSign) fails when that program waits longer, for a
   passphrase or a key touch."
  (* 60 1000))

(def ^{:stratum 0} interrupted-exit
  "The :exit of a call an interrupt ended. No process exits with it, and
   it is neither 0 nor the 1 some git commands use for a difference."
  -1)

(defn ^{:stratum 0} uninterrupted
  "Call `f` with the thread's interrupt flag clear, so that its calls here
   start git, and set the flag again afterwards if it was set: for work
   that must still finish after an interrupt, such as taking a refused fix
   back."
  [f]
  (let [interrupted? (Thread/interrupted)]
    (try (f)
         (finally (when interrupted? (.interrupt (Thread/currentThread)))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run
  "Run `git <args>` in `dir`, starting from environment `env` (it gets
   `release/run-bounded`'s prompt-disabling variables too), under
   `timeout-ms`, with `opts` (:in, :out) passed on. Returns {:exit :out
   :err}; at the deadline exit 124 and :timed-out? true, git and its
   descendants killed. An interrupt kills them too and returns {:exit
   `interrupted-exit` :out \"\" :err <message> :interrupted? true} with the
   thread's interrupt flag set again, so the caller's step fails, the
   interrupt is kept, and the next call here starts no git. Throws when git
   cannot start."
  ([dir env args] (run dir env args {}))
  ([dir env args opts]
   (try+
    (release/run-bounded (into ["git"] args)
                         (merge opts {:dir (str dir) :env env :timeout-ms timeout-ms}))
    (catch InterruptedException e
      (.interrupt (Thread/currentThread))
      {:exit interrupted-exit :out "" :err (ex-message e) :interrupted? true}))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (run "." (release/local-git-env) ["rev-parse" "HEAD"])
  :leave-this-here)
