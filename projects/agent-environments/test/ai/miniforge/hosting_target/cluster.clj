;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.cluster
  "Resolve a named cluster and run its confinement and egress fixtures as
   the configured provider account. No installer privileges are used."
  (:require [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
            [ai.miniforge.agent-environment.interface :as environment]
            [ai.miniforge.hosting-target.config :as config]
            [clojure.string :as str]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} endpoint-query
  ["config" "view" "--minify" "-o"
   "jsonpath={.clusters[0].cluster.server}{\"\\n\"}{.clusters[0].cluster.tls-server-name}"])

(defn- ^{:stratum 0} endpoint
  [{:kubectl/keys [exit out]}]
  (let [[server tls-name] (when (= 0 exit) (map str/trim (str/split-lines (str out))))]
    (when-not (str/blank? server)
      (cond-> {:kubernetes/server server}
        (not (str/blank? tls-name)) (assoc :kubernetes/tls-server-name tls-name)))))

(defn- ^{:stratum 0} safe-call
  "The qualification report may name an exception class, never its text."
  [f]
  (try (f)
       (catch Exception e {:fixture/exception (.getName (class e))})
       (catch AssertionError e {:fixture/exception (.getName (class e))})))

(defn ^{:stratum 0} settings
  "Resolve shipped defaults, requiring the owner to explicitly name the
   provider account's kubeconfig and context. Nil for invalid configuration."
  [config]
  (when (m/validate config/Config config)
    (let [overrides (:cluster/settings config)
          resolved (merge (kubernetes/default-settings) overrides)]
      (when (and (m/validate config/NonBlank (:kubernetes/kubeconfig overrides))
                 (m/validate config/NonBlank (:kubernetes/context overrides))
                 (seq (:kubernetes/runtimes resolved))
                 (nil? (kubernetes/settings-failure resolved)))
        resolved))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pinned-runner
  "Return a runner pinned to the declared server and TLS name. Recheck
   endpoint discovery on every provider's own discovery call; a change
   refuses the discovery and cannot redirect other operations."
  [settings expected-server]
  (let [runner kubernetes/kubectl-run
        pinned (endpoint (safe-call #(runner settings endpoint-query nil)))]
    (when (= expected-server (:kubernetes/server pinned))
      (fn [calls-settings args stdin]
        (if (= endpoint-query args)
          (let [result (runner calls-settings args stdin)]
            (if (= pinned (endpoint result)) result {:kubectl/exit 1 :kubectl/out "" :kubectl/err ""}))
          (runner (merge calls-settings pinned) args stdin))))))

(defn ^{:stratum 1} refusal-results
  [settings runner config]
  (safe-call #(kubernetes/run-refusal-checks settings runner
                                             {:other-class (:cluster/other-class config)})))

(defn ^{:stratum 1} egress-results
  "Every configured isolation level gets its own egress run."
  [settings runner config]
  (let [options (cond-> {:make-provider #(kubernetes/create-provider settings runner)
                         :allowed (:cluster/allowed config)
                         :refused (:cluster/refused config)
                         :receivers-in kubernetes/api-server}
                  (:cluster/egress-check-answer-ms config)
                  (assoc :egress-check-answer-ms (:cluster/egress-check-answer-ms config)))]
    (into {} (map (fn [level]
                    [level (safe-call #(environment/run-egress-conformance (assoc options :isolation level)))]))
          (keys (:kubernetes/runtimes settings)))))

(comment
  (settings {}))
