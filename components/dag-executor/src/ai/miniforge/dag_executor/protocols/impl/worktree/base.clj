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
(ns ai.miniforge.dag-executor.protocols.impl.worktree.base
  "A task worktree's base: the commit its branch starts at, and where the
   base's name was found, in the repository or only on origin."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.worktree :as worktree]
   [ai.miniforge.dag-executor.protocols.impl.worktree.deadline :as deadline]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} resolve-base
  "BRANCH's commit in REPO-PATH and where it was found: BRANCH as given
   (:base-source :local), else origin's remote-tracking ref of that name
   (:remote-tracking), as a branch never checked out here has. Only origin
   is read, not a guess across remotes. When neither resolves :base-sha is
   nil, and :remotes lists the repo's remotes when none is origin. Each
   git call ends by DEADLINE-MS; once it has passed none runs and nothing
   resolves. A lookup that left the thread interrupted, as a cancelled
   timed git does, ends it too: after the local one no origin lookup
   runs, after origin's no remote listing, and the caller sees the
   flag."
  [repo-path branch deadline-ms]
  (if (deadline/past? deadline-ms)
    {:base-sha nil}
    (if-let [sha (worktree/resolve-branch-sha repo-path branch (deadline/timeout-ms deadline-ms))]
      {:base-sha sha :base-source :local}
      (if (.isInterrupted (Thread/currentThread))
        {:base-sha nil}
        (let [tracking (deadline/git-by deadline-ms "-C" repo-path "rev-parse" "--verify" "--quiet"
                                        (str "refs/remotes/origin/" branch "^{commit}"))
              sha      (when (zero? (:exit tracking))
                         (let [out (str/trim (str (:out tracking)))] (when (worktree/object-id? out) out)))
              listed   (when-not (or sha (.isInterrupted (Thread/currentThread)))
                         (deadline/git-by deadline-ms "-C" repo-path "remote"))
              remotes  (when (some-> listed :exit zero?)
                         (vec (remove str/blank? (map str/trim (str/split-lines (:out listed))))))]
          (cond
            sha                                              {:base-sha sha :base-source :remote-tracking}
            (and (seq remotes) (not-any? #{"origin"} remotes)) {:base-sha nil :remotes remotes}
            :else                                            {:base-sha nil}))))))

(defn ^{:stratum 0} missing-text
  "The catalog text for BRANCH resolving neither as given in REPO-PATH nor
   on origin, naming the repo's REMOTES when it has some and none is
   origin."
  [branch repo-path remotes]
  (if (seq remotes)
    (messages/t :worktree/base-missing-no-origin
                {:branch branch :repo repo-path :remotes (str/join ", " remotes)})
    (messages/t :worktree/base-missing {:branch branch :repo repo-path})))
