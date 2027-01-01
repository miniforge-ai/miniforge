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
(ns ai.miniforge.agent-environment-kubernetes.interface
  "API surface class 1: a Kubernetes provider for the agent-environment
   contract. The cluster context is always named in settings, never taken
   from kubectl's current context; each offered isolation level maps to a
   RuntimeClass, and a level with none installed fails preflight rather
   than running on the node default."
  (:require
   [ai.miniforge.agent-environment-kubernetes.access :as access]
   [ai.miniforge.agent-environment-kubernetes.boundary.kubectl :as kubectl]
   [ai.miniforge.agent-environment-kubernetes.boundary.transport :as transport]
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.egress :as egress]
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
   [ai.miniforge.agent-environment-kubernetes.provider :as provider]
   [ai.miniforge.agent-environment-kubernetes.refusal-checks :as refusal-checks]
   [ai.miniforge.agent-environment-kubernetes.settings :as settings]
   [ai.miniforge.anomaly.interface :as anomaly]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Settings
  "Provider settings: `:kubernetes/runtimes` maps each offered isolation
   level to its RuntimeClass (nil for the node default) and node selector.
   To offer keys for shared-kernel workloads with default placement and no
   sidecars, set `:kubernetes/room-api` to a vector of API Service and backend
   endpoints, each an IPv4 `:ip` and TCP `:port`. Hosted placements require
   `:kubernetes/worker-egress` with nonempty `:gateway` (TCP) and `:dns`
   (TCP and UDP) vectors of exact IPv4 and port pairs. Neither setting
   has a default."
  settings/Settings)

(defn ^{:stratum 0} default-settings
  "The shipped defaults: a digest-pinned image and the node-default runtime
   only. They name no context; add `:kubernetes/context` before use."
  []
  @settings/defaults)

(defn ^{:stratum 0} settings-failure
  "Nil when `settings` are valid, else an `invalid-settings` anomaly whose
   data explains the failure."
  [settings]
  (settings/failure settings))

(defn ^{:stratum 0} kubectl-run
  "The kubectl runner `create-provider` uses by default, for callers that
   wrap it: `(kubectl-run settings args stdin)` returns `{:kubectl/exit
   :kubectl/out :kubectl/err}`, or a timeout or unavailable anomaly."
  [settings args stdin]
  (kubectl/run settings args stdin))

(defn ^{:stratum 0} create-provider
  "An `EnvironmentProvider` over `settings`, or the `invalid-settings`
   anomaly. One namespace and one pod per environment; every call on an
   existing environment checks the cluster and namespace its UID names,
   and a release deletes only under that UID. A granted key mounts a
   namespace-scoped kubeconfig and rotating token in the workload. The
   provider implements NamespaceKeyProvider to revoke its binding.
   `runner` (default: kubectl)
   is `(runner settings args stdin)`, shaped like `kubectl-run`."
  ([settings] (create-provider settings kubectl/run))
  ([settings runner]
   (or (settings/failure settings) (provider/->KubernetesProvider settings runner provider/system-now))))

(defn ^{:stratum 0} guard-acquisition
  "Pin the approved kube-system UID and final permission check for one acquisition under the authority lock.
   Use a protected absolute runtime Path dedicated to this host and PID namespace. Supply the approved
   content-hash of the exact UTF-8 config view --minify --flatten --raw -o json output with kuberc disabled.
   Require (exclusive? cluster expected) to confirm the installation authenticates only this cluster
   throughout each operation. Recovery must deny submission and use separate controller authority."
  [runtime cluster allowed? directory expected exclusive?]
  (when (and (instance? ai.miniforge.agent_environment_kubernetes.provider.KubernetesProvider runtime)
             (not (contains? runtime ::provider/acquisition))
             (uuid? cluster) (fn? allowed?) (fn? exclusive?))
    (some-> (transport/freeze runtime directory allowed? expected (partial exclusive? cluster expected))
            (assoc ::provider/acquisition {:cluster (str cluster) :allowed? allowed? :transport-hash expected}))))

(defn ^{:stratum 0} expected-profile
  "Return the namespace profile hash this trusted provider would write at
   the given isolation level. Return nil for a different provider, invalid
   settings or an unmapped level. Makes no cluster calls. The caller must
   independently observe the actual placement and resource limits."
  [runtime isolation]
  (when (and (keyword? isolation)
             (instance? ai.miniforge.agent_environment_kubernetes.provider.KubernetesProvider runtime)
             (nil? (settings/failure (:settings runtime))))
    (handle/profile-hash (:settings runtime) isolation)))

(defn ^{:stratum 0} api-server
  "The `:receivers-in` of `agent-environment`'s `run-egress-conformance`
   for a cluster: the API server, at the address Kubernetes gives every
   container, as a receiver no sandbox may reach. `run` runs an argv in the
   sandbox."
  [run]
  (egress/api-server run))

(defn ^{:stratum 0} observe-workload-termination!
  "Read current container exit evidence using the trusted provider and
   the environment retained from acquire. Does not delete or authorize
   anything. A confirmed exit is not evidence of complete containment."
  [provider environment]
  (provider/observe-termination! provider environment))

(defn ^{:stratum 0} install-access!
  "Install the provider account's access on the cluster `settings` name:
   check that its API server is Kubernetes 1.30 or later, refuse settings
   whose node selector conflicts with a RuntimeClass's own, apply the policy
   step of `provider-rbac.yaml` and the placement parameter derived from
   `settings` and the scheduling of each RuntimeClass they name, look up
   every policy, binding and the parameter, check that the API server
   enforces each policy by dry run as the installer for room rules and
   as a probe account for provider rules, bind the provider's pod access in each
   namespace already labelled as its own, then apply the grant step,
   stopping at the first that fails. Run it as an account that may
   create cluster roles and admission policies, with the settings the
   provider will run under. `{:install/steps [...]}`, with `:install/failure`
   holding the failed call's result or the check's anomaly; or the
   `invalid-settings` or `server-unresolved` anomaly. `runner` as for
   `create-provider`; every call goes to the API server the context named
   at the start. `pause` is called with the milliseconds to wait between
   the check's rounds. An interrupt ends the install with its failure as
   data, the interrupt still set."
  ([settings] (install-access! settings kubectl/run))
  ([settings runner] (install-access! settings runner #(Thread/sleep (long %))))
  ([settings runner pause]
   (or (settings/failure settings)
       (let [endpoint (cluster/endpoint (partial runner settings))]
         (if (anomaly/anomaly? endpoint)
           endpoint
           (access/install! (partial runner (merge settings endpoint)) settings pause))))))

(defn ^{:stratum 0} run-refusal-checks
  "Check that the cluster `settings` name confines the provider account to
   what the hosting-target contract grants it. `runner`, as for
   `create-provider`, must call as that account. Makes one namespace per
   configured isolation level with the provider's role binding, and deletes
   each afterwards. The rest are server dry runs, questions about
   permissions, and requests for commands
   that cannot run, so nothing more is stored and no pod runs. A
   namespace it could not delete stays, named `mf-env-refusals-` and an id,
   and fails the namespace check.
   `:other-class` names an installed RuntimeClass that `settings` do not,
   without scheduling of its own. Where an isolation level has no class
   but its own to try, `:check/runtime-class-refused` is unrun without it.
   Without a configured isolation level, every check is unrun.
   `:other-principals` maps a name to a runner that calls as a principal
   the target's owner does not trust. `:check/other-principals-refused`
   asks as each of them, and is unrun without one. It also tries what each
   one's grants name single objects for, and is unrun when those grants
   cannot all be listed, unless an answer was already wrong.
   Returns a result for each check, as the conformance component does,
   its detail naming each answer that was wrong; or the `invalid-settings`,
   `server-unresolved`, `cluster-read-failed` or `refusal-namespace-unconfirmed`
   anomaly. A namespace with no confirmed fresh-create UID is never used or deleted."
  ([settings runner] (run-refusal-checks settings runner {}))
  ([settings runner opts]
   (or (settings/failure settings)
       (let [endpoint (cluster/endpoint (partial runner settings))]
         (if (anomaly/anomaly? endpoint)
           endpoint
           (let [as #(partial % (merge settings endpoint))]
             (refusal-checks/run-checks settings (as runner) (update opts :other-principals update-vals as))))))))
