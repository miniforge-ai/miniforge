;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.dag-executor.protocols.impl.kubernetes-client
  "Keep legacy transport separate from deadline-bound Pod readiness observations."
  (:require [ai.miniforge.dag-executor.protocols.impl.kubernetes-defaults :as defaults]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes-job-resources :as resources]
            [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
            [ai.miniforge.dag-executor.protocols.impl.runtime.deadline :as deadline]
            [ai.miniforge.dag-executor.protocols.impl.runtime.deadline-command :as command]
            [ai.miniforge.dag-executor.result :as result]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [slingshot.slingshot :refer [try+]])
  (:import [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} terminal-phases
  "A completed or failed capsule cannot be admitted as an interactive Running Pod."
  #{"Failed" "Succeeded"})

(def ^{:stratum 0 :private true} pod-state-path
  "kubectl jsonpath: the Pod's phase, then ` name=ready:exit` for each
   container, the exit code empty unless the container has terminated."
  "jsonpath={.status.phase}{range .status.containerStatuses[*]} {.name}={.ready}:{.state.terminated.exitCode}{end}")

(def ^{:stratum 0 :private true} deadline-reasons
  "Why the transport ends a call at its deadline (`deadline-capture/failure`)."
  #{:deadline :incomplete-output})

(def ^{:stratum 0 :private true} diagnostic-limit
  "Preserve the legacy 200-character cluster availability summary."
  200)

(defn- ^{:stratum 0} pod-state
  "{:phase p :containers {name {:ready? b :exit code-or-nil}}} from what
   `pod-state-path` printed. Any terminated container, `pod-containers` or
   one a webhook added, fails readiness (`probe-ready`)."
  [out]
  (let [[phase & containers] (str/split (str/trim (str out)) #"\s+")]
    {:phase phase
     :containers (into {} (keep #(when-let [[_ container ready exit] (re-matches #"([^=]+)=(true|false):(-?\d*)" %)]
                                   [container {:ready? (= "true" ready) :exit (parse-long exit)}]))
                       containers)}))

(defn- ^{:stratum 0} interrupted []
  (let [error (result/err :pod-interrupted (messages/t :kubernetes/pod-interrupted))]
    (.interrupt (Thread/currentThread))
    error))

(def ^{:stratum 0} copy-timeout-ms
  "Ceiling on one `kubectl cp`, or one session-file `kubectl exec`, as on an
   OCI capsule's copy (`default-copy-timeout-ms`)."
  120000)

(defn ^{:stratum 0} executable
  "`path` to kubectl, or the packaged default."
  [path]
  (or path (:executable (defaults/data))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-kubectl
  "Preserve legacy transport outside readiness; do not claim a local deadline here."
  [kubectl-path & args]
  (try+
    (apply shell/sh (executable kubectl-path) args)
    (catch Exception error
      (when (instance? InterruptedException error)
        (.interrupt (Thread/currentThread)))
      {:exit 1
       :err (.getMessage error)
       :out ""})))

(defn ^{:stratum 1} run-kubectl-bounded
  "Run kubectl `args` with `payload` (bytes, or nil) on its stdin, stopped
   at `timeout-ms`. A run that does not finish (the deadline, an interrupt,
   stdin or output not confirmed) is a failed reply whose :err names it;
   an interrupt stays set on the thread."
  [kubectl-path timeout-ms payload & args]
  (let [reply (command/run! (deadline/after-ms timeout-ms) (into [(executable kubectl-path)] args) payload)]
    (if-let [reason (:reason reply)]
      (assoc reply :err (messages/t :kubernetes/kubectl-stopped {:op (first args) :ms timeout-ms :reason (name reason)}))
      reply)))

(defn- ^{:stratum 1} probe-ready [executable namespace job-name until]
  (let [listing (command/run! until [executable "get" "pods" "-n" namespace
                                     "-l" (str "job-name=" job-name) "-o" "jsonpath={.items[0].metadata.name}"])
        pod-name (when (= 0 (:exit listing)) (some-> (:out listing) str/trim))
        status (when-not (or (str/blank? pod-name) (.isInterrupted (Thread/currentThread)))
                 (command/run! until [executable "get" "pod" pod-name "-n" namespace "-o" pod-state-path]))
        {:keys [phase containers]} (when (= 0 (:exit status)) (pod-state (:out status)))
        [ended {:keys [exit]}] (first (filter (comp :exit val) containers))]
    (cond
      (or (.isInterrupted (Thread/currentThread)) (deadline/expired? until)) nil
      (contains? terminal-phases phase)
      (result/err :pod-failed (messages/t :kubernetes/pod-ended {:phase phase}))
      ended
      (result/err :pod-failed (messages/t :kubernetes/container-ended {:container ended :exit exit}))
      (and (= "Running" phase) (every? #(get-in containers [% :ready?]) resources/pod-containers))
      (result/ok {:pod-name pod-name
                  :status :running}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} cluster-info
  "Whether `kubectl cluster-info` answers. With LEFT-MS, the time left
   before the run's deadline, kubectl is stopped by then, and with none
   left it does not run: the cluster counts as unavailable (N11 §2.2).
   Without, kubectl runs unbounded, as before."
  [kubectl-path left-ms]
  (let [args  ["cluster-info" "--request-timeout=5s"]
        reply (cond
                (nil? left-ms)     (apply run-kubectl kubectl-path args)
                (not (pos? left-ms)) {:exit 1 :out "" :err (messages/t :descriptor/probe-deadline-passed)}
                :else              (apply run-kubectl-bounded kubectl-path left-ms nil args))]
    (if (zero? (:exit reply))
      {:available? true
       :cluster-info (subs (:out reply) 0 (min diagnostic-limit (count (:out reply))))}
      {:available? false
       :reason (:err reply)})))

(defn ^{:stratum 2} get-pod-for-job
  "The first pod of `job-name`, by its job-name label. With `until`
   (System/nanoTime units; nil for none) the lookup ends there, as
   `:pod-timeout`."
  [kubectl-path namespace job-name until]
  (let [args ["get" "pods" "-n" namespace
              "-l" (str "job-name=" job-name) "-o" "jsonpath={.items[0].metadata.name}"]
        {:keys [exit out reason] :as reply}
        (if until
          (command/run! until (into [(executable kubectl-path)] args))
          (apply run-kubectl kubectl-path args))]
    (cond
      (and (zero? exit) (not (str/blank? out))) (result/ok {:pod-name (str/trim out)})
      (deadline-reasons reason) (result/err :pod-timeout (messages/t :kubernetes/pod-lookup-deadline))
      (= :interrupted reason) (interrupted)
      :else (result/err :pod-not-found (or (not-empty (:err reply))
                                           (messages/t :kubernetes/pod-not-found))))))

(defn ^{:stratum 2} wait-for-pod-ready
  "Share one absolute deadline across CLI reads, capture and bounded polling sleeps."
  [kubectl-path namespace job-name {:kubernetes/keys [pod-ready-timeout-ms pod-ready-poll-interval-ms]}]
  (let [until (deadline/after-ms pod-ready-timeout-ms)
        interval-ns (* pod-ready-poll-interval-ms deadline/nanos-per-ms)
        program (executable kubectl-path)]
    (try+
      (loop []
        (cond
          (.isInterrupted (Thread/currentThread)) (interrupted)
          (deadline/expired? until) (result/err :pod-timeout (messages/t :kubernetes/pod-timeout))
          :else
          (if-let [observed (probe-ready program namespace job-name until)]
            observed
            (do
              (.sleep TimeUnit/NANOSECONDS (min interval-ns (deadline/remaining-ns until)))
              (recur)))))
      (catch InterruptedException _ (interrupted)))))

(comment (executable nil))
