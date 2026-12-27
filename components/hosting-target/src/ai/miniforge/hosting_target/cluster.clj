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
            [malli.core :as m]
            [malli.util :as mu]))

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

(def ^{:private true :stratum 0} CommandFile
  "What the cluster qualification command takes: a cluster, its name and
   whose it is."
  (mu/merge config/Cluster
            [:map
             [:target/name [:re #"[A-Za-z0-9][A-Za-z0-9._-]*"]]
             [:target/origin [:enum :target/local :target/owner]]]))

(defn- ^{:stratum 0} as-principal
  "Call as `principal`: its kubeconfig and context in place of the provider's."
  [runner principal settings args stdin]
  (runner (merge settings principal) args stdin))

(defn- ^{:stratum 0} refusing-pods
  "Call as `runner` does, except that no pod is made: a provider over it
   stops part way."
  [runner settings args stdin]
  (if (and (= "create" (first args)) (str/includes? (str stdin) "\"kind\":\"Pod\""))
    {:kubectl/exit 1 :kubectl/out "" :kubectl/err "Error from server (Forbidden): refused by the suite"}
    (runner settings args stdin)))

(def ^{:stratum 0} worker-scope :egress/hosted-worker)

(defn- ^{:stratum 0} worker-receivers [{:keys [gateway dns]}]
  (into {} (map-indexed (fn [i {:keys [ip port]}]
                          [i {:receiver/host ip :receiver/port port}]))
        (concat gateway dns)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} settings
  "Resolve shipped defaults, requiring the owner to explicitly name the
   provider account's kubeconfig and context. Nil when `config` does not
   match `schema`, a `CommandFile` unless given, or names no usable
   provider."
  ([config] (settings CommandFile config))
  ([schema config]
   (when (m/validate schema config)
     (let [overrides (:cluster/settings config)
           resolved (merge (kubernetes/default-settings) overrides)]
       (when (and (m/validate config/NonBlank (:kubernetes/kubeconfig overrides))
                  (m/validate config/NonBlank (:kubernetes/context overrides))
                  (seq (:kubernetes/runtimes resolved))
                  (nil? (kubernetes/settings-failure resolved)))
         resolved)))))

(defn ^{:stratum 1} egress-scopes [settings]
  (cond-> (vec (keys (:kubernetes/runtimes settings)))
    (:kubernetes/worker-egress settings) (conj worker-scope)))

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
  (let [principals (update-vals (:cluster/other-principals config) #(partial as-principal runner %))
        options (cond-> {:other-class (:cluster/other-class config)} (seq principals) (assoc :other-principals principals))]
    (safe-call #(kubernetes/run-refusal-checks settings runner options))))

(defn ^{:stratum 1} contract-results
  "What the provider contract's suite finds of the provider at isolation
   `level`."
  [settings runner level]
  (let [provider (partial kubernetes/create-provider settings)]
    (safe-call #(environment/run-conformance {:make-provider (partial provider runner)
                                              :make-partial-provider (partial provider (partial refusing-pods runner))
                                              :isolation level}))))

(defn ^{:stratum 1} probe
  "Probe a worker placement separately from each ordinary isolation level."
  [settings runner config scope]
  (let [worker? (= scope worker-scope)
        level (if worker? :isolation/dedicated-kernel scope)
        allowed (if worker? (worker-receivers (:kubernetes/worker-egress settings)) (:cluster/allowed config))
        options (cond-> {:make-provider #(kubernetes/create-provider settings runner)
                         :isolation level :hosted-worker? worker?
                         :allowed allowed :refused (:cluster/refused config)
                         :receivers-in kubernetes/api-server}
                  (:cluster/egress-check-answer-ms config)
                  (assoc :egress-check-answer-ms (:cluster/egress-check-answer-ms config)))]
    (if (get-in settings [:kubernetes/runtimes level])
      (safe-call #(environment/run-egress-conformance options))
      [{:check/id :check/egress-confined :check/outcome :check/unrun :check/detail {}}])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} egress-results [settings runner config]
  (into {} (for [scope (egress-scopes settings)]
             [scope (probe settings runner config scope)])))

(comment
  (settings {}))
