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
(ns ai.miniforge.workflow.dag-merge-capsule-anomaly
  "The DAG's multi-parent anomalies for a governed task, whose parents are
   merged in its capsule (`capsule-merge/merge-parents!`) when it is
   acquired, not on the host. A merge error there fails the acquisition
   with :anomalies.executor/acquisition-failed and the error under
   :acquisition/error; `acquisition-anomaly` maps its code to the anomaly
   the host merge gives for the same failure. A parent with no pushed
   commit recorded fails the task before acquisition
   (`parent-not-pushed-anomaly`)."
  (:require
   [ai.miniforge.workflow.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} code-anomalies
  "Each `merge-parents!` error code, and Kubernetes' refusal of merge
   parents, with the multi-parent anomaly category it maps to and the
   :merge/reason the anomaly carries, when it has one."
  {:merge-conflict             {:category :anomalies/dag-multi-parent-conflict}
   :merge-unrelated-histories  {:category :anomalies/dag-multi-parent-unrelated-histories}
   :merge-parent-unresolvable  {:category :anomalies/dag-multi-parent-branch-unresolvable :reason :unresolvable}
   :merge-parent-stale         {:category :anomalies/dag-multi-parent-branch-unresolvable :reason :stale}
   :merge-parent-invalid       {:category :anomalies/dag-multi-parent-branch-name-invalid}
   :merge-parent-check-failed  {:category :anomalies/dag-multi-parent-merge-failed :reason :merge-parent-check-failed}
   :merge-failed               {:category :anomalies/dag-multi-parent-merge-failed :reason :merge-failed}
   :merge-git-too-old          {:category :anomalies/dag-multi-parent-merge-failed :reason :merge-git-too-old}
   :merge-parents-without-repo {:category :anomalies/dag-multi-parent-merge-failed :reason :merge-parents-without-repo}
   :merge-parents-unsupported  {:category :anomalies/dag-multi-parent-strategy-unsupported}})

(def ^{:stratum 0} kept-data-keys
  "The keys of a merge error's data its anomaly keeps: the parents, the
   conflicted paths, and git's command, exit and output."
  [:merge/parents :merge/conflicts :merge/strategy :merge/branch
   :merge/expected-sha :merge/actual-sha
   :git/command :git/exit :git/output :git/stderr])

(defn ^{:stratum 0} parent-not-pushed-anomaly
  "Anomaly: task `task-id`'s parent `parent-id` has no branch and pushed
   commit in the run's branch registry, so its capsule cannot check and
   merge it."
  [task-id parent-id]
  {:anomaly/category :anomalies/dag-multi-parent-branch-unresolvable
   :anomaly/message  (messages/t :dag.merge/parent-not-pushed {:parent parent-id})
   :task/id          task-id
   :merge/parent     {:task/id parent-id}
   :merge/reason     :not-pushed})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} acquisition-anomaly
  "The multi-parent anomaly for task `task-id` whose acquisition failed
   with THROWN-DATA (the ex-data of the acquisition failure), or nil when
   it is no acquisition failure or its error code is no merge error. Its
   message is the merge error's own, which names the conflicted paths or
   the parent."
  [task-id thrown-data]
  (let [{:keys [code message data]} (:acquisition/error thrown-data)
        {:keys [category reason]} (get code-anomalies code)]
    (when (and category (= :anomalies.executor/acquisition-failed (:anomaly/category thrown-data)))
      (cond-> (merge (select-keys data kept-data-keys)
                     {:anomaly/category category
                      :anomaly/message  message
                      :task/id          task-id
                      :merge/error-code code})
        reason (assoc :merge/reason reason)))))

(comment ::governed-merge-anomalies)
