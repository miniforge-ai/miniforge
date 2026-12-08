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
(ns ai.miniforge.agent-environment-kubernetes.cluster-target
  "Which cluster the agent-environment cluster tests may change: a local
   kind cluster, or a native cluster the operator names by its API server.
   Any other configuration, or both at once, selects none, so the tests
   never read the default kubeconfig or reach a cluster nobody named."
  (:require
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [clojure.edn :as edn]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} kind-context-env "MINIFORGE_KIND_CONTEXT")

(def ^{:stratum 0} kind-kubeconfig-env
  "The required kubeconfig file holding the kind context. A `kind-*` name
   alone does not show the cluster is local, so the default kubeconfig is
   never used."
  "MINIFORGE_KIND_KUBECONFIG")

(def ^{:stratum 0} native-context-env "MINIFORGE_NATIVE_CONTEXT")

(def ^{:stratum 0} native-kubeconfig-env "MINIFORGE_NATIVE_KUBECONFIG")

(def ^{:stratum 0} native-server-env
  "The API server URL a native run must reach, exactly as its kubeconfig
   names it for the context: the operator's statement of which cluster the
   run may change."
  "MINIFORGE_NATIVE_SERVER")

(def ^{:stratum 0} native-settings-env
  "An optional EDN file of provider settings merged over the defaults for a
   native run, such as a mirrored image or a RuntimeClass mapping."
  "MINIFORGE_NATIVE_SETTINGS")

(def ^{:stratum 0} server-query
  "Reads the context's API server URL from the kubeconfig file; no cluster call."
  ["config" "view" "--minify" "-o" "jsonpath={.clusters[0].cluster.server}"])

(defn- ^{:stratum 0} env-value [var-name] (not-empty (str/trim (str (System/getenv var-name)))))

(defn ^{:stratum 0} loopback-server?
  "True when an https API server URL names a host on this machine, where
   kind publishes its API server; a remote cluster under a `kind-*` name
   does not. The whole authority must be a host and an optional port, so
   user-info such as `127.0.0.1:6443@remote` matches nothing, and the host
   must match exactly, so `127.0.0.1.example.com` is not local."
  [server]
  (contains? #{"127.0.0.1" "localhost" "[::1]"}
             (second (re-find #"\Ahttps://(\[[^\]]*\]|[^:/@\[\]]+)(?::[0-9]+)?(?:/.*)?\z" (str server)))))

(defn ^{:stratum 0} on-context
  "The shipped defaults pointed at context `ctx` in `config-file`."
  [ctx config-file]
  (-> (kubernetes/default-settings)
      (assoc :kubernetes/context ctx)
      (assoc :kubernetes/kubeconfig config-file)))

(defn- ^{:stratum 0} overlay
  "The settings in the EDN file at `path`, read as data; none without a path."
  [path]
  (if path (edn/read-string (slurp path)) {}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} server-of
  "The API server URL `config-file` names for `ctx`, read from that file alone."
  [ctx config-file]
  (str/trim (str (:kubectl/out (kubernetes/kubectl-run (on-context ctx config-file) server-query nil)))))

(defn- ^{:stratum 1} both-named?
  []
  (boolean (and (env-value kind-context-env) (env-value native-context-env))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} kind-settings
  "Settings for the local kind cluster the environment names: a `kind-*`
   context in a dedicated kubeconfig file whose API server for it is on
   loopback. Nil otherwise, or when a native cluster is named too."
  []
  (let [ctx (env-value kind-context-env)
        config-file (env-value kind-kubeconfig-env)]
    (when (and ctx config-file (not (both-named?)) (str/starts-with? ctx "kind-")
               (loopback-server? (server-of ctx config-file)))
      (on-context ctx config-file))))

(defn ^{:stratum 2} native-settings
  "Settings for the native cluster the environment names: a context in a
   dedicated kubeconfig file whose API server for it is exactly the one the
   operator named, with the optional settings file merged over. Nil
   otherwise, or when a kind cluster is named too."
  []
  (let [ctx (env-value native-context-env)
        config-file (env-value native-kubeconfig-env)
        named (env-value native-server-env)]
    (when (and ctx config-file named (not (both-named?)) (= named (server-of ctx config-file)))
      (merge (on-context ctx config-file) (overlay (env-value native-settings-env))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (loopback-server? "https://127.0.0.1:6443")
  (kind-settings)
  :rcf)
