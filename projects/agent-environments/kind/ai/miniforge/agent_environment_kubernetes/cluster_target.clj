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
  "API surface class 1 (test harness). Which cluster the agent-environment
   cluster tests may change: a local kind cluster, or a native cluster the
   operator names by its API server. Any other configuration, or both at
   once, selects none, so the tests never read the default kubeconfig or
   reach a cluster nobody named; every call then goes to the checked server."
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
   native run, such as a mirrored image or a RuntimeClass mapping. A map
   setting merges entry by entry, so mapping the dedicated kernel keeps the
   default shared-kernel runtime."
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

(defn- ^{:stratum 0} merged-setting
  "`override` over `default`, entry by entry when both are maps, so an
   overlay naming one runtime keeps the others."
  [default override]
  (if (and (map? default) (map? override)) (merge default override) override))

(defn- ^{:stratum 0} overlay [path] (if path (edn/read-string (slurp path)) {}))

(defn- ^{:stratum 0} chosen [settings server] {:cluster/settings settings :cluster/server server})

(defn ^{:stratum 0} pinned-run
  "Calls `run` with `server`, the API server checked when the cluster was
   chosen, pinned over whatever the provider resolved, so a kubeconfig
   retargeted later in the run cannot move a call to another cluster."
  [run server settings args stdin]
  (run (assoc settings :kubernetes/server server) args stdin))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} on-context
  "The shipped defaults with `overrides` merged over, pointed at context
   `ctx` in `config-file`. The context and file go on last, so no settings
   file can send a run to a cluster other than the one checked."
  [overrides ctx config-file]
  (-> (merge-with merged-setting (kubernetes/default-settings) overrides)
      (assoc :kubernetes/context ctx)
      (assoc :kubernetes/kubeconfig config-file)))

(defn ^{:stratum 1} server-of
  "The API server URL that `settings`' kubeconfig file names for its
   context, read from that file alone."
  [settings]
  (str/trim (str (:kubectl/out (kubernetes/kubectl-run settings server-query nil)))))

(defn ^{:stratum 1} local-kind
  "`settings` and the API server their `kind-*` context names in their
   kubeconfig file, as `read-server` reads it, when that server is on
   loopback. Nil otherwise; without a context and a file nothing is read."
  [settings read-server]
  (let [{:kubernetes/keys [context kubeconfig]} settings
        server (when (and context kubeconfig (str/starts-with? context "kind-")) (read-server settings))]
    (when (loopback-server? server)
      (chosen settings server))))

(defn ^{:stratum 1} named-native
  "`settings` and `server` when the context they name in their kubeconfig
   file has exactly that API server, as `read-server` reads it. Nil
   otherwise; without a context, a file and a server nothing is read."
  [settings server read-server]
  (let [{:kubernetes/keys [context kubeconfig]} settings]
    (when (and context kubeconfig server (= server (read-server settings)))
      (chosen settings server))))

(defn- ^{:stratum 1} both-named?
  [env]
  (boolean (and (env kind-context-env) (env native-context-env))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} kind-target
  "The local kind cluster the environment names, as `local-kind` gives it;
   nil when it names none, or names a native cluster too. `env` looks up a
   variable and `read-server` reads a kubeconfig's server; the process
   environment and the kubeconfig file when not given."
  ([] (kind-target env-value server-of))
  ([env read-server]
   (when-not (both-named? env)
     (local-kind (on-context {} (env kind-context-env) (env kind-kubeconfig-env)) read-server))))

(defn ^{:stratum 2} native-target
  "The native cluster the environment names, as `named-native` gives it,
   with the optional settings file merged under the named context; nil when
   it names none, or names a kind cluster too. `env` and `read-server` as
   for `kind-target`."
  ([] (native-target env-value server-of))
  ([env read-server]
   (when-not (both-named? env)
     (named-native (on-context (overlay (env native-settings-env))
                               (env native-context-env)
                               (env native-kubeconfig-env))
                   (env native-server-env)
                   read-server))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (loopback-server? "https://127.0.0.1:6443")
  (kind-target)
  :rcf)
