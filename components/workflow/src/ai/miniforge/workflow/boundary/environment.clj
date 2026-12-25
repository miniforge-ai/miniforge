;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.boundary.environment
  "Best-effort environment effects that never hide critical causes."
  (:require [ai.miniforge.dag-executor.interface :as dag]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [ai.miniforge.response.interface :as response]
            [ai.miniforge.workflow.messages :as messages]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} preserve-critical! [throwable]
  (when-let [fatal (cleanup/fatal-cause throwable)] (cleanup/propagate! fatal)))

(defn- ^{:stratum 0} warn-release! [message]
  (println (messages/t :env/release-failed {:error message})))

(def ^{:stratum 0} ^:private git-not-run-exit
  "Exit code reported when git could not be run at all."
  -1)

(defn ^{:stratum 0} parent-env
  "The environment git starts from: this process's. A function so tests
   can supply another."
  []
  (into {} (System/getenv)))

(defn ^{:stratum 0} refuse-acquisition! [mode result]
  (response/throw-anomaly! :anomalies.executor/acquisition-failed
                           (messages/t :env/acquisition-failed {:error (get-in result [:error :message])})
                           {:mode mode :acquisition/error (:error result)}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} report-release [result]
  (when (dag/err? result) (warn-release! (get-in result [:error :message])))
  result)

(defn ^{:stratum 1} publish-persisted! [stream workflow-id data]
  (try+ (events/publish! stream (events/workspace-persisted stream workflow-id data))
    (catch Object _ (preserve-critical! (:throwable &throw-context)) nil)))

(defn ^{:stratum 1} publish-open-egress! [stream workflow-id capsule-id status]
  (try+ (events/publish! stream (events/capsule-open-egress stream workflow-id capsule-id status))
    (catch Object _ (preserve-critical! (:throwable &throw-context)) nil)))

(defn ^{:stratum 1} publish-workspace-fallback! [stream workflow-id environment-id fallback]
  (try+ (events/publish! stream (events/workspace-fallback stream workflow-id environment-id fallback))
    (catch Object _ (preserve-critical! (:throwable &throw-context)) nil)))

(defn ^{:stratum 1} git
  "Run git in REPO with ARGS. Returns `{:exit :out :err}` as
   `clojure.java.shell/sh` does; a failure to run git is `git-not-run-exit`
   with its message. An interrupt or fatal error is rethrown, never
   returned as a result."
  [repo & args]
  (try+ (apply shell/sh "git" "-C" (str repo) args)
    (catch Object _
      (let [error (:throwable &throw-context)]
        (preserve-critical! error)
        {:exit git-not-run-exit :out "" :err (str (ex-message error))}))))

(defn ^{:stratum 1} head-sha [working-dir]
  (when working-dir
    (try+
      (let [{:keys [exit out]} (shell/sh "git" "-C" (str working-dir) "rev-parse" "HEAD")]
        (when (zero? exit) (str/trim out)))
      (catch Object _ (preserve-critical! (:throwable &throw-context)) nil))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} repository-git
  "`git` with ARGS in REPO, from `parent-env` without the variables that
   bind git to one repository, as the git on PATH lists them
   (`git rev-parse --local-env-vars`). A GIT_DIR or GIT_WORK_TREE a git
   hook exported would otherwise make git act on that repository, not
   REPO."
  [repo & args]
  (let [{:keys [exit out]} (git "." "rev-parse" "--local-env-vars")
        bound (when (zero? exit) (remove str/blank? (str/split-lines out)))]
    (apply git repo (concat args [:env (apply dissoc (parent-env) bound)]))))

(defn ^{:stratum 2} release! [executor environment-id]
  (when (and executor environment-id)
    (try+ (report-release (dag/release-environment! executor environment-id))
      (catch Object _
        (let [error (:throwable &throw-context)]
          (preserve-critical! error)
          (warn-release! (ex-message error)))))))

(comment ::environment-effect-boundary)
