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
(ns ai.miniforge.agent-environment-kubernetes.check-pod
  "One readiness check run in a pod of its own, from a pinned image, apart
   from the workload, so nothing in the workload can touch it. The pod has
   the check's timeout plus `:kubernetes/check-start-ms` to start and end,
   as its `activeDeadlineSeconds` too. The provider reads it every
   `:kubernetes/check-poll-ms` until its container ends, its deadline
   passes, or it waits on an image error, then deletes it and waits until
   it is gone. Everything the check started ends with the pod. A cancel
   deletes every check pod in the namespace."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.messages :as msg]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} image-errors
  "Waiting reasons that say the container cannot start from its image or
   its configuration, so waiting longer would not start it."
  #{"ErrImagePull" "ImagePullBackOff" "ErrImageNeverPull" "InvalidImageName" "CreateContainerConfigError"})

(def ^{:stratum 0} deadline-reason "A pod's status reason once its `activeDeadlineSeconds` passed." "DeadlineExceeded")

(def ^{:stratum 0} nanos-per-ms 1000000)

(defn- ^{:stratum 0} now-ns [] (System/nanoTime))

(defn- ^{:stratum 0} container-state
  "The check container's current state in `pod`, nil before it has one."
  [pod]
  (some #(when (= manifests/check-container-name (:name %)) (:state %)) (get-in pod [:status :containerStatuses])))

(defn- ^{:stratum 0} failed
  "The anomaly `subtype`, with `data`, unmarked."
  [subtype data]
  (anomaly/sub-anomaly :unavailable subtype (msg/t subtype) data))

(defn- ^{:stratum 0} kubectl-error
  "kubectl's exit and trimmed error output in `result`, as anomaly data."
  [result]
  (let [err (str/trim (str (:kubectl/err result)))]
    {:kubectl/exit (:kubectl/exit result)
     :kubectl/err err}))

(defn- ^{:stratum 0} paused!
  "Sleep `ms`: true once it returns; false when an interrupt ended it, the
   interrupt then set again on the thread."
  [ms]
  (try+
    (Thread/sleep (long ms))
    true
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      false)))

(defn- ^{:stratum 0} unseen
  "`answer` marked `:call/may-still-run?`: a check pod may still run."
  [answer]
  (assoc-in answer [:anomaly/data :call/may-still-run?] true))

(defn ^{:stratum 0} cleared!
  "Delete every check pod in `namespace` through `run`, by its label, and
   wait until each is gone. kubectl's result, or the runner's anomaly."
  [run namespace]
  (run ["delete" "pods" "-n" namespace "-l" (str manifests/check-label "=true") "--ignore-not-found=true"
        "--grace-period=1" "--wait=true"] nil))

(defn- ^{:stratum 0} removed!
  "Delete `pod` and wait until it is gone, so the check has stopped. A call
   made with the thread's interrupt set is stopped at once, so the
   interrupt is cleared for the call, which then does not wait, and set
   again after, even if it throws."
  [run namespace pod]
  (let [interrupted? (Thread/interrupted)]
    (try+
      (run ["delete" "pod" pod "-n" namespace "--ignore-not-found=true" "--grace-period=1"
            (str "--wait=" (not interrupted?))] nil)
      (finally (when interrupted? (.interrupt (Thread/currentThread)))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} system-clock
  "The JVM's nanosecond clock, and a sleep that answers false once an interrupt ended it."
  {:clock/now-ns now-ns
   :clock/pause! paused!})

(defn- ^{:stratum 1} refusal
  "The API's refusal of the check pod, on quota, admission or any other
   reason, with kubectl's error; the runner's anomaly as it is."
  [result]
  (if (anomaly/anomaly? result)
    result
    (failed :anomalies.agent-environment-kubernetes/check-pod-refused (kubectl-error result))))

(defn- ^{:stratum 1} unconfirmed!
  "Delete `pod`, whose create the API did not confirm and did not refuse,
   whatever the delete answers, then give that create's `result` marked,
   since the pod may already exist or be made after the delete, and run
   until its deadline: the runner's anomaly, or `check-pod-unconfirmed`
   with kubectl's error."
  [run namespace pod result]
  (removed! run namespace pod)
  (unseen (if (anomaly/anomaly? result)
            result
            (failed :anomalies.agent-environment-kubernetes/check-pod-unconfirmed (kubectl-error result)))))

(defn- ^{:stratum 1} settled
  "`answer` once its container had ended, or once the delete returned
   with the pod gone, which it waits for unless the thread's interrupt is
   set. Otherwise the pod may still run: an anomaly is marked so, and a
   timeout is not reported, the delete's own anomaly,
   `check-pod-interrupted` for a delete that did not wait, or
   `check-pod-undeleted` given instead, marked so."
  [answer removed]
  (let [gone? (and (cluster/ok? removed) (not (.isInterrupted (Thread/currentThread))))]
    (cond
      (or (contains? answer :pod/exit-code) gone?) answer
      (anomaly/anomaly? answer) (unseen answer)
      (anomaly/anomaly? removed) (unseen removed)
      (cluster/ok? removed) (unseen (failed :anomalies.agent-environment-kubernetes/check-pod-interrupted {}))
      :else (unseen (failed :anomalies.agent-environment-kubernetes/check-pod-undeleted (kubectl-error removed))))))

(defn- ^{:stratum 1} awaited
  "Read `pod` every `poll-ms` until a read shows an answer or `until`, in
   nanoseconds on `clock`, has passed, pausing through `clock`. The answer:
   `{:pod/timed-out? true}` once the pod's deadline or `until` passed; its
   container's end; `check-pod-unstarted` while the container waits on an
   image error; a failed or unparseable read's anomaly; or
   `check-pod-interrupted` once an interrupt ended a pause."
  [run namespace pod poll-ms until {:clock/keys [now-ns pause!]}]
  (loop []
    (let [read (run ["get" "pod" pod "-n" namespace "-o" "json"] nil)
          read-pod (cluster/parsed read)
          {:keys [terminated waiting]} (container-state read-pod)
          message (str (:message terminated))
          left-ms (quot (- until (now-ns)) nanos-per-ms)]
      (cond
        (not (cluster/ok? read)) (cluster/unreadable read)
        (anomaly/anomaly? read-pod) read-pod
        (= deadline-reason (get-in read-pod [:status :reason])) {:pod/timed-out? true}
        terminated {:pod/exit-code (:exitCode terminated)
                    :pod/message message
                    :pod/reason (:reason terminated)}
        (contains? image-errors (:reason waiting)) (failed :anomalies.agent-environment-kubernetes/check-pod-unstarted
                                                           {:pod/waiting-reason (:reason waiting)})
        (not (pos? left-ms)) {:pod/timed-out? true}
        (pause! (min poll-ms left-ms)) (recur)
        :else (failed :anomalies.agent-environment-kubernetes/check-pod-interrupted {})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} ran
  "Run `spec`, `{:pod/image :pod/argv}`, in a check pod in `placed`'s
   namespace for `timeout-ms` and the start allowance, through `run`, then
   delete the pod. How its container ended, `{:pod/exit-code :pod/message
   :pod/reason}`; `{:pod/timed-out? true}`; `check-pod-refused` when the
   API refused the pod, and nothing ran; `check-pod-unstarted`; or a read's
   anomaly. A create `cluster/created-outcome` reads as uncertain, its
   answer lost, unparseable or not a refusal, is `unconfirmed!`: deleted
   too, then marked.
   `placed` is the target with its namespace UID and the isolation level
   its namespace records; `clock`, as `system-clock` is, times the wait."
  [run settings placed spec timeout-ms clock]
  (let [namespace (:target/namespace placed)
        pod (str manifests/check-pod-prefix (random-uuid))
        window-ms (+ timeout-ms (:kubernetes/check-start-ms settings))
        until (+ ((:clock/now-ns clock)) (* nanos-per-ms window-ms))
        deadline-seconds (quot (+ window-ms 999) 1000)
        runtime (get-in settings [:kubernetes/runtimes (keyword "isolation" (str (:target/isolation placed)))])
        manifest (manifests/check-pod-manifest settings runtime placed pod spec deadline-seconds)
        answer (cluster/create! run manifest)
        object (cluster/parsed answer)
        created (if (anomaly/anomaly? object) object answer)
        outcome (cluster/created-outcome created)]
    (case outcome
      :outcome/failed (refusal created)
      :outcome/applied (settled (awaited run namespace pod (:kubernetes/check-poll-ms settings) until clock)
                                (removed! run namespace pod))
      (unconfirmed! run namespace pod created))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (container-state {:status {:containerStatuses [{:name "check" :state {:terminated {:exitCode 0}}}]}})
  :rcf)
