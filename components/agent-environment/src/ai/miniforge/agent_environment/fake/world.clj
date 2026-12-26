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
(ns ai.miniforge.agent-environment.fake.world
  "The fake provider's in-memory world: one map per namespace holding its
   UID, readiness, files, cancellation and the commands and checks run in it."
  (:require
   [ai.miniforge.agent-environment.messages :as msg]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} provision-steps
  "The steps a fake provision walks, in order."
  [:step/namespace :step/workload])

(def ^{:stratum 0} default-capabilities
  "Both isolation levels and generous ceilings, so tests opt into refusals."
  {:capabilities/provider :provider/fake
   :capabilities/isolation #{:isolation/shared-kernel :isolation/dedicated-kernel}
   :capabilities/max-limits {:limits/cpu-millicores 16000
                             :limits/memory-mib 65536
                             :limits/ephemeral-storage-mib 262144}})

(defn ^{:stratum 0} step [name outcome] {:step/name name :step/outcome outcome})

(defn ^{:stratum 0} live
  "The namespace `target` names, only while it still has `target`'s UID."
  [world target]
  (let [space (get world (:target/namespace target))]
    (when (and space (= (:target/uid target) (:uid space)))
      space)))

(defn ^{:stratum 0} revoked [world target]
  (cond-> world (live world target) (assoc-in [(:target/namespace target) :key-revoked?] true)))

(defn ^{:stratum 0} echo
  "The default exec: exit zero with the argv joined as stdout, at once."
  [command]
  {:exec/exit 0 :exec/stdout (str/join " " (:exec/argv command)) :exec/stderr ""})

(defn ^{:stratum 0} missing
  [target]
  (anomaly/anomaly :not-found (msg/t :fake/target-missing) {:target target}))

(defn ^{:stratum 0} file-missing
  [path]
  (anomaly/anomaly :not-found (msg/t :fake/file-missing) {:path path}))

(defn ^{:stratum 0} provisioned
  "`world` with `namespace` created, in one step, unless the name is taken."
  [world namespace uid generation applied]
  (cond-> world (and (seq applied) (not (contains? world namespace)))
          (assoc namespace {:uid uid :generation generation :ready? (contains? (set applied) :step/workload)
                            :files {} :cancelled? false})))

(defn ^{:stratum 0} cancel-outcome
  "A fake cannot stop a scripted exec or check mid-call: with one running, a
   cancel is unconfirmed; with none, it is applied; with no namespace, it failed."
  [space]
  (cond
    (nil? space) :outcome/failed
    (pos? (get space :in-flight 0)) :outcome/uncertain
    :else :outcome/applied))

(defn ^{:stratum 0} counted
  "`world` with `namespace`'s in-flight count moved by `f`, only while that
   namespace still has `uid`: a deleted or replaced namespace is left alone."
  [world namespace uid f]
  (if (= uid (get-in world [namespace :uid]))
    (update-in world [namespace :in-flight] (fnil f 0))
    world))

(defn ^{:stratum 0} recreated
  "`world` after an outside actor recreates `namespace` under its own UID,
   without this controller's generation."
  [world namespace]
  (update world namespace assoc :uid (str (random-uuid)) :generation nil :key-revoked? false))

(defn ^{:stratum 0} interrupted
  "A readiness call cut short by an interrupt, as `reason` with `data`; the
   thread's interrupt flag is set again for the caller."
  [reason data]
  (.interrupt (Thread/currentThread))
  (refusal/reason-anomaly reason data))

(defn ^{:stratum 0} wait
  "The fake's default way to spend `ms`: the calling thread sleeps."
  [ms]
  (when (pos? ms) (Thread/sleep (long ms))))

(def ^{:stratum 0} cluster-domain
  "The cluster domain a fake environment reports: Kubernetes' default."
  "cluster.local")

(defn- ^{:stratum 0} serves?
  "True when `service` is `check`'s Service, with its port and a ready endpoint."
  [{:check/keys [service port]} {service-name :service/name :service/keys [ports ready-endpoints]}]
  (and (= service service-name) (contains? ports port) (boolean (seq ready-endpoints))))

(defn- ^{:stratum 0} exited
  "A command check's result from the exec answer `ran`, or its anomaly."
  [ran]
  (cond
    (anomaly/anomaly? ran) ran
    (:exec/timed-out? ran) {:result/timed-out? true}
    :else {:result/exit-code (:exec/exit ran)}))

(defn- ^{:stratum 0} named
  "`outcome` as `check`'s result, or the anomaly it is."
  [outcome check]
  (if (anomaly/anomaly? outcome) outcome (assoc outcome :result/check (:check/name check))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} sleeping
  "The default command check run: `echo`, except that `sleep N` spends N
   seconds through `wait!` first, as the command would. Past the run's
   `:exec/timeout-ms` it spends only that and answers `:exec/timed-out?`.
   A duration that is not a whole number of seconds, zero or more, exits 1
   at once, as `sleep` does."
  [wait!]
  (fn [{[program seconds] :exec/argv budget :exec/timeout-ms :as command}]
    (let [n (when (= "sleep" program) (some-> seconds parse-long))]
      (cond
        (not= "sleep" program) (echo command)
        (or (nil? n) (neg? n)) {:exec/exit 1 :exec/stdout "" :exec/stderr (msg/t :fake/sleep-invalid)}
        (> n (quot budget 1000)) (do (wait! budget) {:exec/timed-out? true})
        :else (do (wait! (* 1000 n)) (echo command))))))

(defn ^{:stratum 1} baseline-state
  "The fake's read of an environment holding no workloads: ready, since
   nothing in it waits or fails."
  [target]
  {:observed/environment-uid (:target/uid target)
   :observed/namespace (:target/namespace target)
   :observed/cluster-domain cluster-domain
   :observed/refusals []
   :observed/workloads []
   :observed/services []
   :observed/jobs []})

(defn ^{:stratum 1} with-file
  "`world` with `text` at `path`, only while `target`'s namespace still has
   its UID."
  [world target path text]
  (if (live world target)
    (assoc-in world [(:target/namespace target) :files path] text)
    world))

(defn ^{:stratum 1} started
  "`world` with `command` recorded and counted in flight, only while
   `target`'s namespace still has its UID."
  [world target command]
  (let [namespace (:target/namespace target)]
    (if (live world target)
      (-> world
          (update-in [namespace :commands] (fnil conj []) command)
          (update-in [namespace :in-flight] (fnil inc 0)))
      world)))

(defn ^{:stratum 1} walk-steps
  "Applied steps before `fail-step`, then the failed one; later steps are
   never attempted."
  [fail-step]
  (let [[applied failed] (split-with #(not= fail-step %) provision-steps)]
    {:applied (vec applied) :failed (first failed)}))

(defn ^{:stratum 1} deletable?
  "Delete only the namespace `target` provisioned. A cleanup that never
   learned the UID deletes by name, the only handle it has."
  [world target]
  (or (nil? (:target/uid target)) (some? (live world target))))

(defn ^{:stratum 1} check-outcome
  "What running `check` shows in an environment read as `state`. An HTTP or
   TCP check reaches only a Service `state` lists with a ready endpoint on
   the check's port; a command or image check runs its argv through
   `exec-fn`."
  [state exec-fn check timeout-ms]
  (let [reached? (boolean (some #(serves? check %) (:observed/services state)))]
    (case (:check/kind check)
      :check/http (if reached? {:result/status (:check/expect-status check)} {:result/connected? false})
      :check/tcp {:result/connected? reached?}
      (exited (exec-fn {:exec/argv (:check/argv check) :exec/timeout-ms timeout-ms})))))

(defn ^{:stratum 1} with-check
  "`world` with `check` recorded and counted in flight, as `started` counts
   a command, only while `target`'s namespace still has its UID."
  [world target check]
  (let [namespace (:target/namespace target)]
    (if (live world target)
      (-> world
          (update-in [namespace :checks] (fnil conj []) check)
          (update-in [namespace :in-flight] (fnil inc 0)))
      world)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} checking!
  "Record `check` and count it in flight, then run it against
   `observed-fn`'s read of the baseline until it ends; a namespace that no
   longer has `target`'s UID is a missing target."
  [state target observed-fn exec-fn check timeout-ms]
  (let [[before _] (swap-vals! state with-check target check)]
    (if (live before target)
      (try
        (named (check-outcome (observed-fn (baseline-state target)) exec-fn check timeout-ms) check)
        (finally (swap! state counted (:target/namespace target) (:target/uid target) dec)))
      (missing target))))

(defn ^{:stratum 2} running!
  "Check the UID, record `command` and count it in flight in one step, then
   run `exec-fn` and return its result; a namespace that no longer has
   `target`'s UID is a missing target and runs nothing."
  [state target command exec-fn]
  (let [[before _] (swap-vals! state started target command)]
    (if (live before target)
      (try
        (exec-fn command)
        (finally (swap! state counted (:target/namespace target) (:target/uid target) dec)))
      (missing target))))

(defn ^{:stratum 2} delete-outcome
  "What deleting `target` from `world` reports: an absent namespace is
   already gone, another UID's is refused, an unconfirmed delete is uncertain."
  [world target uncertain?]
  (cond
    (nil? (get world (:target/namespace target))) :outcome/applied
    (not (deletable? world target)) :outcome/failed
    uncertain? :outcome/uncertain
    :else :outcome/applied))

(defn ^{:stratum 2} delete
  "`world` after deleting `target`, only when the delete is confirmed."
  [world target uncertain?]
  (if (and (some? (get world (:target/namespace target)))
           (deletable? world target)
           (not uncertain?))
    (dissoc world (:target/namespace target))
    world))
