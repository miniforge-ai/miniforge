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
(ns ai.miniforge.workflow-compliance-scanner.phases
  "Phase interceptors for the compliance scan and execute workflows.

   Four pure-code phases — no LLM invocation:
     :compliance-scan     — scan repo for violations via compiled policy pack
     :compliance-classify — classify each violation as auto-fixable or needs-review
     :compliance-plan     — generate delta report + remediation work spec
     :compliance-execute  — apply auto-fixable fixes, commit, open PRs per rule

   Context threading:
     :compliance-scan     stores :output at [:execution/phase-results :compliance-scan :result :output]
     :compliance-classify reads from that path, stores classified violations
     :compliance-plan     reads classified violations, writes files, stores plan
     :compliance-execute  reads plan, applies fixes, commits, creates PRs"
  (:require
   [ai.miniforge.anomaly.interface            :as anomaly]
   [ai.miniforge.compliance-scanner.interface :as compliance-scanner]
   [ai.miniforge.phase.interface              :as phase]
   [ai.miniforge.phase.interface.gate :as phase-gate]))

;------------------------------------------------------------------------------ Layer 0

;; Helpers
(defn- ^{:stratum 0} resolve-repo-path
  "Resolve the repository path from context.
   Prefers explicit [:execution/input :repo-path] when provided (cross-repo scan),
   then :execution/worktree-path (isolation), then '.'."
  [ctx]
  (or (get-in ctx [:execution/input :repo-path])
      (get ctx :execution/worktree-path)
      "."))

(defn- ^{:stratum 0} resolve-standards-path
  "Resolve the standards path from context.
   Prefers [:execution/input :standards-path], then '.standards'."
  [ctx]
  (or (get-in ctx [:execution/input :standards-path])
      ".standards"))

(defn- ^{:stratum 0} resolve-rules
  "Resolve which rules to apply from context input.
   Defaults to :always-apply."
  [ctx]
  (get-in ctx [:execution/input :rules] :always-apply))

;; Default configs
(def ^{:stratum 0} default-scan-config
  {:agent nil
   :gates []
   :budget {:tokens 5000 :iterations 1 :time-seconds 300}})

(def ^{:stratum 0} default-classify-config
  {:agent nil
   :gates []
   :budget {:tokens 1000 :iterations 1 :time-seconds 60}})

(def ^{:stratum 0} default-plan-config
  {:agent nil
   :gates []
   :budget {:tokens 5000 :iterations 1 :time-seconds 120}})

(def ^{:stratum 0} default-execute-config
  {:agent nil
   :gates []
   :budget {:tokens 5000 :iterations 1 :time-seconds 1800}})

(defn- ^{:stratum 0} refused-result
  "The phase result that fails with `refusal`, an anomaly."
  [refusal]
  {:status :error
   :error  {:message (:anomaly/message refusal)
            :data    (:anomaly/data refusal)}})

(defn ^{:stratum 0} leave-compliance-scan
  "Post-processing for compliance scan phase.

   Records violation count in metrics. A scan that refused a rule fails the
   phase as `error-compliance-scan` does, with the refusals under
   `[:phase :error :data :rules-refused]`: it is not counted as completed."
  [ctx]
  (let [start-time    (get-in ctx [:phase :started-at])
        end-time      (System/currentTimeMillis)
        duration-ms   (- end-time start-time)
        result        (get-in ctx [:phase :result])
        scan-result   (:output result)
        violation-count (count (get scan-result :violations []))
        failed?       (not (phase/result-succeeded? result))]
    (-> ctx
        (assoc-in [:phase :ended-at] end-time)
        (assoc-in [:phase :duration-ms] duration-ms)
        (assoc-in [:phase :status] (phase-gate/completed-status (:phase ctx)))
        (assoc-in [:phase :metrics] {:violation-count violation-count
                                     :duration-ms     duration-ms})
        (assoc-in [:execution/phase-results :compliance-scan :result] result)
        (cond-> failed?       (update :phase phase/fail-phase (:error result))
                (not failed?) (phase-gate/count-completed :compliance-scan))
        (update-in [:execution/metrics :duration-ms] (fnil + 0) duration-ms))))

(defn ^{:stratum 0} error-compliance-scan
  "Handle compliance scan phase errors."
  [ctx ex]
  (-> ctx
      (assoc-in [:phase :status] :failed)
      (assoc-in [:phase :error] (phase/exception-error ex))))

(defn ^{:stratum 0} leave-compliance-classify
  "Post-processing for compliance classify phase.

   Records auto-fixable and needs-review counts in metrics."
  [ctx]
  (let [start-time    (get-in ctx [:phase :started-at])
        end-time      (System/currentTimeMillis)
        duration-ms   (- end-time start-time)
        classified    (get-in ctx [:phase :result :output :classified-violations] [])
        auto-fixable  (count (filter :auto-fixable? classified))
        needs-review  (count (remove :auto-fixable? classified))]
    (-> ctx
        (assoc-in [:phase :ended-at] end-time)
        (assoc-in [:phase :duration-ms] duration-ms)
        (assoc-in [:phase :status] (phase-gate/completed-status (:phase ctx)))
        (assoc-in [:phase :metrics] {:auto-fixable  auto-fixable
                                     :needs-review  needs-review
                                     :duration-ms   duration-ms})
        (assoc-in [:execution/phase-results :compliance-classify :result]
                  (get-in ctx [:phase :result]))
        (phase-gate/count-completed :compliance-classify)
        (update-in [:execution/metrics :duration-ms] (fnil + 0) duration-ms))))

(defn ^{:stratum 0} error-compliance-classify
  "Handle compliance classify phase errors."
  [ctx ex]
  (-> ctx
      (assoc-in [:phase :status] :failed)
      (assoc-in [:phase :error] (phase/exception-error ex))))

(defn ^{:stratum 0} leave-compliance-plan
  "Post-processing for compliance plan phase.

   Records task count in metrics. A plan whose work spec or delta report
   was not written fails the phase as `leave-compliance-scan` does, with the
   writer's refusal as the error: it is not counted as completed."
  [ctx]
  (let [start-time  (get-in ctx [:phase :started-at])
        end-time    (System/currentTimeMillis)
        duration-ms (- end-time start-time)
        result      (get-in ctx [:phase :result])
        task-count  (get-in result [:output :task-count] 0)
        failed?     (not (phase/result-succeeded? result))]
    (-> ctx
        (assoc-in [:phase :ended-at] end-time)
        (assoc-in [:phase :duration-ms] duration-ms)
        (assoc-in [:phase :status] (phase-gate/completed-status (:phase ctx)))
        (assoc-in [:phase :metrics] {:task-count  task-count
                                     :duration-ms duration-ms})
        (assoc-in [:execution/phase-results :compliance-plan :result] result)
        (cond-> failed?       (update :phase phase/fail-phase (:error result))
                (not failed?) (phase-gate/count-completed :compliance-plan))
        (update-in [:execution/metrics :duration-ms] (fnil + 0) duration-ms))))

(defn ^{:stratum 0} error-compliance-plan
  "Handle compliance plan phase errors."
  [ctx ex]
  (-> ctx
      (assoc-in [:phase :status] :failed)
      (assoc-in [:phase :error] (phase/exception-error ex))))

(defn ^{:stratum 0} leave-compliance-execute
  "Post-processing for compliance execute phase.

   Records in metrics the PRs, the violations fixed, the files changed and
   the files refused. A run that left the repo off where it started fails
   the phase as `leave-compliance-plan` does: it is not counted as
   completed. Other refusals leave the phase completed."
  [ctx]
  (let [start-time       (get-in ctx [:phase :started-at])
        end-time         (System/currentTimeMillis)
        duration-ms      (- end-time start-time)
        result           (get-in ctx [:phase :result])
        output           (:output result)
        failed?          (not (phase/result-succeeded? result))
        files-refused    (count (get output :files-refused []))
        pr-count         (count (get output :prs []))
        violations-fixed (get output :violations-fixed 0)
        files-changed    (get output :files-changed 0)]
    (-> ctx
        (assoc-in [:phase :ended-at] end-time)
        (assoc-in [:phase :duration-ms] duration-ms)
        (assoc-in [:phase :status] (phase-gate/completed-status (:phase ctx)))
        (assoc-in [:phase :metrics] {:pr-count         pr-count
                                     :violations-fixed violations-fixed
                                     :files-changed    files-changed
                                     :files-refused    files-refused
                                     :duration-ms      duration-ms})
        (assoc-in [:execution/phase-results :compliance-execute :result] result)
        (cond-> failed?       (update :phase phase/fail-phase (:error result))
                (not failed?) (phase-gate/count-completed :compliance-execute))
        (update-in [:execution/metrics :duration-ms] (fnil + 0) duration-ms))))

(defn ^{:stratum 0} error-compliance-execute
  "Handle compliance execute phase errors."
  [ctx ex]
  (-> ctx
      (assoc-in [:phase :status] :failed)
      (assoc-in [:phase :error] (phase/exception-error ex))))

;------------------------------------------------------------------------------ Layer 1

;; :compliance-scan interceptor
(defn ^{:stratum 1} enter-compliance-scan
  "Execute compliance scan phase.

   Calls compliance-scanner/scan and stores ScanResult in context. When the
   scan refused a rule the result is an error carrying the refusals, since
   the scan did not run every rule; `leave-compliance-scan` fails the phase."
  [ctx]
  (let [start-time     (System/currentTimeMillis)
        repo-path      (resolve-repo-path ctx)
        standards-path (resolve-standards-path ctx)
        rules          (resolve-rules ctx)
        scan-result    (compliance-scanner/scan repo-path standards-path {:rules rules})
        incomplete     (compliance-scanner/incomplete-scan-anomaly scan-result)]
    (phase/enter-context ctx :compliance-scan nil [] default-scan-config start-time
                         (if incomplete
                           {:status :error
                            :output scan-result
                            :error  {:message (:anomaly/message incomplete)
                                     :data    (select-keys (:anomaly/data incomplete)
                                                           [:rules-refused])}}
                           {:status :success :output scan-result}))))

;; :compliance-classify interceptor
(defn ^{:stratum 1} enter-compliance-classify
  "Execute compliance classify phase.

   Reads violations from scan phase results, classifies them, stores output."
  [ctx]
  (let [start-time  (System/currentTimeMillis)
        violations  (get-in ctx [:execution/phase-results :compliance-scan :result :output :violations] [])
        classified  (compliance-scanner/classify violations)]
    (phase/enter-context ctx :compliance-classify nil [] default-classify-config start-time
                                {:status :success :output {:classified-violations classified}})))

;; :compliance-plan interceptor
(defn ^{:stratum 1} enter-compliance-plan
  "Execute compliance plan phase.

   Reads classified violations, generates plan, writes work spec and delta
   report to disk, stores plan output in context. When either writer
   refused, as for a path through a symbolic link in the scanned repo, the
   result is an error carrying the first refusal and no plan, so no fix is
   applied from it; `leave-compliance-plan` fails the phase."
  [ctx]
  (let [start-time     (System/currentTimeMillis)
        repo-path      (resolve-repo-path ctx)
        standards-path (resolve-standards-path ctx)
        classified     (get-in ctx [:execution/phase-results :compliance-classify :result :output :classified-violations] [])
        the-plan       (compliance-scanner/plan classified repo-path)
        spec-written   (compliance-scanner/write-work-spec! (:work-spec the-plan) repo-path)
        report-written (compliance-scanner/write-delta-report! repo-path standards-path classified the-plan)
        refused        (first (filter anomaly/anomaly? [spec-written report-written]))]
    (phase/enter-context ctx :compliance-plan nil [] default-plan-config start-time
                         (if refused
                           (refused-result refused)
                           {:status :success
                            :output {:plan       the-plan
                                     :task-count (count (:dag-tasks the-plan))}}))))

;; :compliance-execute interceptor
(defn ^{:stratum 1} enter-compliance-execute
  "Execute compliance execute phase.

   Reads the plan from phase results, applies auto-fixable violations to files
   in the worktree, commits per rule, and opens one GitHub PR per rule. When
   the repo could not be switched back to where it started, the result is an
   error that says so, with the output kept; `leave-compliance-execute` fails
   the phase."
  [ctx]
  (let [start-time (System/currentTimeMillis)
        repo-path  (resolve-repo-path ctx)
        plan       (get-in ctx [:execution/phase-results :compliance-plan :result :output :plan])
        output     (compliance-scanner/execute! plan repo-path)
        stranded   (first (filter compliance-scanner/return-failed? (:files-refused output)))]
    (phase/enter-context ctx :compliance-execute nil [] default-execute-config start-time
                         (assoc (if stranded (refused-result stranded) {:status :success})
                                :output output))))

;------------------------------------------------------------------------------ Layer 2

;; Registry methods
(defmethod ^{:stratum 2} phase/get-phase-interceptor-method :compliance-scan
  [config]
  (let [merged (phase/merge-with-defaults config)]
    {:name   ::compliance-scan
     :config merged
     :enter  (fn [ctx] (enter-compliance-scan (assoc ctx :phase-config merged)))
     :leave  leave-compliance-scan
     :error  error-compliance-scan}))

(defmethod ^{:stratum 2} phase/get-phase-interceptor-method :compliance-classify
  [config]
  (let [merged (phase/merge-with-defaults config)]
    {:name   ::compliance-classify
     :config merged
     :enter  (fn [ctx] (enter-compliance-classify (assoc ctx :phase-config merged)))
     :leave  leave-compliance-classify
     :error  error-compliance-classify}))

(defmethod ^{:stratum 2} phase/get-phase-interceptor-method :compliance-plan
  [config]
  (let [merged (phase/merge-with-defaults config)]
    {:name   ::compliance-plan
     :config merged
     :enter  (fn [ctx] (enter-compliance-plan (assoc ctx :phase-config merged)))
     :leave  leave-compliance-plan
     :error  error-compliance-plan}))

(defmethod ^{:stratum 2} phase/get-phase-interceptor-method :compliance-execute
  [config]
  (let [merged (phase/merge-with-defaults config)]
    {:name   ::compliance-execute
     :config merged
     :enter  (fn [ctx] (enter-compliance-execute (assoc ctx :phase-config merged)))
     :leave  leave-compliance-execute
     :error  error-compliance-execute}))

;; Register defaults on load
(phase/register-phase-defaults! :compliance-scan     default-scan-config)

(phase/register-phase-defaults! :compliance-classify default-classify-config)

(phase/register-phase-defaults! :compliance-plan     default-plan-config)

(phase/register-phase-defaults! :compliance-execute  default-execute-config)

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Check registered defaults
  (phase/phase-defaults :compliance-scan)
  (phase/phase-defaults :compliance-classify)
  (phase/phase-defaults :compliance-plan)
  (phase/phase-defaults :compliance-execute)

  ;; Get interceptors
  (phase/get-phase-interceptor-method {:phase :compliance-scan})
  (phase/get-phase-interceptor-method {:phase :compliance-classify})
  (phase/get-phase-interceptor-method {:phase :compliance-plan})
  (phase/get-phase-interceptor-method {:phase :compliance-execute})

  :leave-this-here)
