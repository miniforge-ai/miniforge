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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.launch
  "Launch plan and capsule-isolation security gate for the OCI-CLI executor."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.execution-plan :as execution-plan]
   [ai.miniforge.dag-executor.plan-security :as plan-security]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.env
    :refer [agent-credential-names filter-env-by-trust merge-no-proxy normalize-env
            provider-variable refused-env-name? untrusted-env-blanks]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image
    :refer [pullable-reference? qualified-tag-reference? task-image-key task-repository-image]]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.dag-executor.workspace :as workspace]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.response.interface :as response]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

;; ============================================================================
;; Configuration
;; ============================================================================
(def ^{:stratum 0} default-workdir "/workspace")

(defn ^{:stratum 0} agent-backend
  "The backend whose CLI the capsule runs: env-config's :agent-backend, or
   else the configured [:llm :backend]. `build-launch-plan` keeps its
   credentials, and `gateway-acquire/prepare` refuses a model gateway of
   another backend."
  [env-config]
  ;; `or`, not a get default: the user config is read only when env-config
  ;; names no backend.
  (or (:agent-backend env-config)
      (get-in (config/load-merged-config) [:llm :backend])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} build-launch-plan
  "Assemble the execution plan for a pending launch from what the launch site
   actually knows: the resolved image digest, the caller's mounts / env /
   trust level from env-config, and the capsule's keep-alive command. Optional
   fields (:time-limit-ms :memory-limit-mb :network-profile :secrets-refs)
   pass through only when env-config carries them — absent fields stay absent
   rather than being filled with guesses. The :env keys are normalized to
   strings so the plan conforms to ExecutionPlanSchema, and secrets are
   dropped for an :untrusted plan (`filter-env-by-trust`). A nil or unknown
   :trust-level becomes :untrusted, so neither the secret filter nor the
   read-only mount rule can be skipped by a malformed value. The filter keeps
   the agent's credentials: `agent-credential-names` and those of the agent
   backend, env-config's :agent-backend or else the configured [:llm :backend],
   plus the names env-config's :env-passthrough lists. An :untrusted plan
   also sets `untrusted-env-blanks` for `image-env`, the image's ENV as
   {name value}, under any value env-config gives. A plan for a capsule that
   clones env-config's :repo-url marks its workdir safe for git
   (`workspace/safe-workdir-env`), after the untrusted filter, which drops a
   caller's GIT_CONFIG_* tuples.

   A launch whose model gateway serves the agent's credential (N11-delta-2
   §5.8.3) carries :model-gateway/credential-names, every variable the
   backend reads a credential from, :model-gateway/capsule-env, the
   gateway's URL and the run's token, and :model-gateway/no-proxy, the
   gateway's host names. Then no credential name is kept at any trust
   level, one the image's ENV sets is blanked, and the capsule env is set
   last, over any value the launch gives those names, so the capsule holds
   the token and never the value. NO_PROXY and no_proxy keep the value the
   capsule would otherwise have and gain the gateway's names, so a proxy
   variable in the capsule does not divert its gateway traffic. Without a
   plan value, which replaces what the runtime adds, that is the image's
   ENV value and :model-gateway/runtime-no-proxy's, the {name value} of
   both in the runtime CLI's own env: a local Podman passes its proxy
   variables into the capsule, and an env file entry replaces them
   (measured on Podman 5.8.3). An :untrusted plan blanks them first.

   This one plan is both what `check-plan-security` inspects and what
   `create-container` receives as :execution-plan, so the plan the gate
   checked is the plan that runs."
  ([image-digest env-config] (build-launch-plan image-digest env-config {}))
  ([image-digest env-config image-env]
   (let [trust-level (get execution-plan/trust-levels (:trust-level env-config) :untrusted)
         backend     (agent-backend env-config)
         served      (:model-gateway/credential-names env-config)
         keep-names  (cond-> (-> agent-credential-names
                                 (into (llm/backend-credential-env backend))
                                 (into (map name) (:env-passthrough env-config)))
                       served (#(apply disj % served)))
         env         (apply dissoc
                            (filter-env-by-trust (normalize-env (get env-config :env {}))
                                                 trust-level keep-names)
                            served)
         plan-env    (cond-> (cond->> env
                               (= :untrusted trust-level)
                               (merge (untrusted-env-blanks image-env keep-names)))
                       served
                       (#(merge %
                                (into {} (for [n served :when (contains? image-env n)] [n ""]))
                                (:model-gateway/capsule-env env-config)
                                (into {} (for [n ["NO_PROXY" "no_proxy"]
                                               :let [runtime   (:model-gateway/runtime-no-proxy env-config)
                                                     inherited (remove str/blank? [(get image-env n) (get runtime n)])]]
                                           [n (merge-no-proxy (get % n (str/join "," inherited))
                                                              (:model-gateway/no-proxy env-config))])))))]
     (cond-> {:image-digest image-digest
              :command      ["sleep" "infinity"]
              :mounts       (get env-config :mounts [])
              :env          (cond-> plan-env
                              (:repo-url env-config)
                              (workspace/safe-workdir-env image-env (get env-config :workdir default-workdir)))
              :trust-level  trust-level}
       (:time-limit-ms env-config)   (assoc :time-limit-ms (:time-limit-ms env-config))
       (:memory-limit-mb env-config) (assoc :memory-limit-mb (:memory-limit-mb env-config))
       (:network-profile env-config) (assoc :network-profile (:network-profile env-config))
       (:secrets-refs env-config)    (assoc :secrets-refs (:secrets-refs env-config))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} security-gate-check
  "Run the capsule-isolation security gate for a pending launch. Resolves the
   image's content-addressed digest via `digest-fn` (injected for testing),
   builds the launch plan the gate inspects via `build-launch-plan`, and
   applies `plan-security/check-plan-security`. The host-path allowlist is the
   sandbox workdir and the capsule's session directory (:session-host-dir,
   mounted read-only by `session-files/with-session-mount`).

   Returns `result/ok` carrying the gate decision when the launch may proceed
   (a passing gate may still carry non-blocking :security/warnings — e.g. a
   non-rootless runtime in OSS), or `result/err :security-policy-violation`
   with the findings on a hard-stop. A nil digest fails closed (hard-stop),
   since a plan with no pinned digest cannot satisfy require-image-digest-pin.
   Its message says what to do, by case. Task images and every reference to
   their repositories are never pulled: for a task image's catalog
   reference, rebuild it and check that the runtime can inspect it
   (`:oci/task-image-not-local`); for another reference to a task image's
   repository, which a rebuild does not make, use the catalog reference or
   make this one local (`:oci/task-repository-ref-not-local`). For another
   plain, fully qualified digest reference, whose pull or inspect failed,
   check the digest and registry access (`:oci/pinned-image-not-local`); for
   a plain, fully qualified tag reference, which is never pulled, pull it or
   give it by digest (`:oci/image-not-local`); for any other reference,
   which is never pulled, give it in one of those forms or make it local
   (`:oci/image-ref-not-plain`).

   A passing result also carries the checked `:launch-plan`;
   `acquire-environment!` creates the container FROM that plan — its digest as
   the immutable image reference, the plan itself as create-container's
   :execution-plan.

   A plan env name `refused-env-name?` flags is a hard-stop at every
   trust level: such a name is not one env-file assignment, and Podman
   reads `*` or a trailing `*` in `-e NAME` as a pattern that copies every
   matching variable of its own environment into the container.

   `image-env-fn` (injected) gives the pinned image's ENV, whose secrets an
   :untrusted plan blanks (`untrusted-env-blanks`). An :untrusted launch
   whose image ENV cannot be read fails closed, and so does a model gateway
   launch at any trust level, since a served credential the ENV sets must
   be blanked.

   env-config's :model-gateway/provider-env, the backend's declared
   `:provider-env`, lists the variables that take the agent CLI off the
   gateway. A launch whose capsule would hold one non-blank, from the
   launch env, a passed-through variable or the image's ENV, fails at
   every trust level with :egress/provider-mode-unsupported naming it
   (N11-delta-2 §5.8.1)."
  [descriptor image env-config digest-fn image-env-fn]
  (let [digest          (digest-fn descriptor image)
        image-env       (when digest (image-env-fn descriptor digest))
        plan            (build-launch-plan digest env-config image-env)
        security-config {:host-path-allowlist (cond-> #{(get env-config :workdir default-workdir)}
                                                (:session-host-dir env-config)
                                                (conj (:session-host-dir env-config)))
                         :rootless-action     plan-security/default-rootless-action}
        decision        (plan-security/check-plan-security plan descriptor security-config)
        bad-names       (filter refused-env-name? (keys (:env plan)))
        provider        (provider-variable (:model-gateway/provider-env env-config) (:env plan) image-env)]
    (cond
      (nil? digest)
      (result/err :security-policy-violation
                  (let [catalog (task-repository-image image)]
                    (messages/t (cond
                                  (task-image-key image)           :oci/task-image-not-local
                                  catalog                          :oci/task-repository-ref-not-local
                                  (pullable-reference? image)      :oci/pinned-image-not-local
                                  (qualified-tag-reference? image) :oci/image-not-local
                                  :else                            :oci/image-ref-not-plain)
                                {:image image :catalog catalog}))
                  {:security/findings (:security/findings decision)})

      (response/anomaly-map? decision)
      (result/err :security-policy-violation
                  (:anomaly/message decision)
                  {:security/findings (:security/findings decision)})

      (seq bad-names)
      (result/err :security-policy-violation
                  (messages/t :oci/env-name-refused {:names (str/join ", " (map pr-str bad-names))}))

      (and (= :untrusted (:trust-level plan)) (nil? image-env))
      (result/err :security-policy-violation (messages/t :oci/image-env-unreadable {:image image}))

      ;; A gateway launch blanks every served credential the image's ENV
      ;; sets (`build-launch-plan`); an ENV it cannot read could hold one.
      (and (seq (:model-gateway/credential-names env-config)) (nil? image-env))
      (result/err :security-policy-violation (messages/t :gateway/image-env-unreadable {:image image}))

      provider
      (result/err :egress/provider-mode-unsupported
                  (messages/t :gateway/provider-mode-unsupported {:variable provider})
                  {:variable provider})

      :else
      (result/ok (assoc (:output decision) :launch-plan plan)))))
