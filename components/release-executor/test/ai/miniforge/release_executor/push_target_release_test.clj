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
(ns ai.miniforge.release-executor.push-target-release-test
  "A release whose push the reads of where it goes refuse fails with the
   refusal as its type, pushes nothing and opens no PR, with a run id (the
   push is an effect transaction) and without one."
  (:require
   [ai.miniforge.release-executor.fake-remote :as remote]
   [ai.miniforge.release-executor.pipeline :as pipeline]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} release!
  "Release over the fake remote `state`, with a run id when `run-id?`."
  [state run-id?]
  (pipeline/execute-release-phase
   {:workflow/artifacts [] :workflow/spec {:spec/description "Add the feature"}}
   (cond-> {:executor (remote/executor state (fn [_ _]) (fn [_ _])) :environment-id "fake-env"
            :worktree-path "/tmp/wt" :create-pr? true
            :effect-store-dir (:effect-store-dir @state)}
     run-id? (assoc :provenance {:workflow (random-uuid) :origin (random-uuid)}))
   {:release-meta {:release/branch-name "feature/x"
                   :release/commit-message "feat: add the feature"
                   :release/pr-title "feat: add the feature"
                   :release/pr-body "## Summary\nAdds the feature"}}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-refused-push-fails-the-release-with-the-refusal-s-type
  (doseq [run-id?                  [true false]
          [given keys-out expected] [["a remote group named origin"
                                      "remotes.origin other\nremote.origin.url git@github.com:o/r.git" :origin-group]
                                     ["no URL for origin" "" :origin-unconfigured]]]
    (testing (str (if run-id? "with" "without") " a run id: given " given " → the release fails as " expected
                  ", nothing is pushed and no PR is opened")
      (let [state (atom (assoc (remote/initial-state) :origin-keys keys-out))]
        (try
          (let [result (release! state run-id?)]
            (is (not (:success? result)))
            (is (= expected (:type (first (:errors result)))))
            (is (empty? (:pushed @state)))
            (is (empty? (:prs @state))))
          (finally (fs/delete-tree (:effect-store-dir @state))))))))
