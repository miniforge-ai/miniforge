;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-management platform
;; Author: Christopher Lester
;; Line: christopher@miniforge.ai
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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-acquire
  "The model gateway of one OCI acquisition (N11-delta-2 §5.8.9), for a
   launch whose env-config names `:model-gateway/backend`: the refusals
   that come before anything exists, the env-config the security gate
   checks, the sidecar's start before the capsule, the capsule's attach to
   the gateway network, and the sidecar's release after the capsule.

   `gateways` is the executor's atom of container name -> `start!` record.
   The record is put there as soon as the sidecar starts, before the
   capsule is created, so a release by environment id, the timeout's
   included, finds it. Only the token and the credential names travel: the
   value stays in `resolve-gateway`'s :value, which reaches the sidecar
   alone. A launch without the key gets no gateway and no change."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition :refer [attach-outcome! attached-outcomes
                                                                                 default-acquisition-timeout-ms]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.env :refer [normalize-env]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway :as gateway]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-sidecar :as sidecar]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-topology :as topology]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.launch :as launch]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.throwables :refer [tree-data]]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.model-gateway.interface :as model-gateway]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} runtime-no-proxy
  "The runtime CLI's own NO_PROXY and no_proxy, {name value}, from
   `process-env`: what the runtime passes into the capsule when the plan
   sets neither (`launch/build-launch-plan`)."
  [process-env]
  (into {} (for [n ["NO_PROXY" "no_proxy"] :let [v (get process-env n)] :when v] [n v])))

(defn ^{:stratum 0} backend-label
  "How a refusal names `x`, a value given as a backend: a keyword as itself,
   anything else by its type's name only, so a credential given by mistake
   is never copied into the refusal."
  [x]
  (cond (keyword? x) x
        (nil? x)     "nil"
        :else        (.getName (class x))))

(defn ^{:stratum 0} image-wait-ms
  "How long the gateway image build may hold the acquisition: its timeout,
   or `default-acquisition-timeout-ms` when env-config disables it."
  [env-config]
  (let [ms (get env-config :acquisition-timeout-ms default-acquisition-timeout-ms)]
    (if (and ms (pos? ms)) ms default-acquisition-timeout-ms)))

(defn ^{:stratum 0} merged-release
  "The release result of a capsule (`capsule`) whose gateway's release gave
   `gateway`, nil when it had none, or an acquire's failure (`capsule`)
   with its rollback's release of the gateway. Both released: the
   capsule's data with the gateway's evidence entry. A failed sidecar release is the result,
   its data holding the entry and the capsule's data, :released? included,
   under :capsule. A failed capsule release stays the result,
   with the gateway's outcome under `[:error :data :model-gateway]`, and
   what a failed gateway release left (`rollback-release!`) under
   `[:error :data :gateway-left]`."
  [capsule gateway]
  (cond
    (nil? gateway)               capsule
    (not (result/ok? capsule))   (cond-> (assoc-in capsule [:error :data :model-gateway]
                                                   (if (result/ok? gateway) (:data gateway) (:error gateway)))
                                   (get-in gateway [:error :data :gateway-left])
                                   (assoc-in [:error :data :gateway-left] (get-in gateway [:error :data :gateway-left])))
    (result/ok? gateway)         (result/ok (merge (:data capsule) (dissoc (:data gateway) :released?)))
    :else                        (assoc-in gateway [:error :data :capsule] (:data capsule))))

(defn ^{:stratum 0} check-qualified
  "Ok unless `profile` needs an isolated network and the runtime's live
   facts do not match its registry qualification (`network/check-isolated`,
   N11-delta-2 §8.1). `runtime-facts` derefs to the executor's facts, nil
   when it keeps none, and is read only for such a profile."
  [descriptor profile runtime-facts]
  (if (some #{network/isolated-capability} (get topology/profile-capabilities profile))
    (network/check-isolated descriptor (some-> runtime-facts deref))
    (result/ok nil)))

(defn- ^{:stratum 0} keep-left-record!
  "Records `record`, what a failed start could not remove, under the
   capsule's `capsule-name` unless another record holds that name."
  [gateways capsule-name record]
  (when record
    (swap! gateways #(if (contains? % capsule-name) % (assoc % capsule-name record)))))

(defn ^{:stratum 0} attach!
  "Attaches the capsule `container` (its id) to each network `record`, the
   record `start!` gave this launch, names for it (`:capsule-attach`,
   §5.8.2), after `create`, on the runtime's default network. Another
   acquisition's record of the same name is never read. Ok with no record;
   else the first failure."
  [descriptor record container]
  (reduce (fn [ok net]
            (let [r (network/connect! descriptor net container)]
              (if (result/ok? r) ok (reduced r))))
          (result/ok nil)
          (:capsule-attach record)))

(defn ^{:stratum 0} release!
  "Releases the gateway recorded for `container-name`, after its capsule
   (`sidecar/release!`), and forgets the record once the sidecar is
   released, so a failed release can be retried. `attempt`, when not nil,
   limits it to that launch's gateway, so a failed acquire never releases
   the gateway of another acquisition that holds the same name, and is
   nil when that launch recorded none. With no record and no `attempt`, as
   `release-environment!` calls it, it removes nothing of the gateway: nil
   when no container or network has a name the gateway would have, else
   `sidecar/check-unowned`'s failure (§5.8.9)."
  [descriptor gateways container-name attempt]
  (let [record (some-> gateways deref (get container-name))]
    (cond
      (and (nil? record) (nil? attempt))
      (sidecar/check-unowned descriptor container-name (topology/expected-names container-name))

      (and record (or (nil? attempt) (= attempt (:attempt record))))
      (let [r (sidecar/release! descriptor record)]
        (when (result/ok? r)
          (swap! gateways #(if (= record (get % container-name)) (dissoc % container-name) %)))
        r))))

(defn ^{:stratum 0} left
  "What a failed release left recorded under `container-name`: its
   attempt, sidecar name and network names, and nothing else, so it holds
   no secret. nil when none is recorded, or when `attempt`, not nil, is
   another launch's."
  [gateways container-name attempt]
  (when-let [record (some-> gateways deref (get container-name))]
    (when (or (nil? attempt) (= attempt (:attempt record)))
      (select-keys record [:attempt :sidecar :networks]))))

(defn ^{:stratum 0} late-failure!
  "Logs `r`, an acquire that failed after its caller stopped waiting (its
   deadline or an interrupt), which no caller holds, when it carries what its gateway's rollback release left
   (`:gateway-left`): its code and that record, which holds no secret.
   It runs no release: the rollback already tried twice. nil otherwise."
  [logger r]
  (when-let [what (get-in r [:error :data :gateway-left])]
    (log/warn logger :dag-executor :oci/late-acquire-left
              {:message (messages/t :oci/late-acquire-left {:attempt (:attempt what)})
               :data    {:code (get-in r [:error :code]) :gateway-left what}})))

(def ^:private ^{:stratum 0} evidence-keys
  [:evidence/model-gateway :evidence/model-gateway-unavailable])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-evidence-of
  "`r`, a release's result, with the evidence entry of `first-release`, when
   it holds one, in place of its own: a release after the sidecar is gone
   finds none. Complete evidence (`:evidence/model-gateway`) that `r` read
   is kept: the first release's entry replaces only an unavailable marker
   or none."
  [r first-release]
  (let [entry (select-keys (get-in first-release [:error :data]) evidence-keys)
        own   (if (result/ok? r) (:data r) (get-in r [:error :data]))
        swap  #(merge (apply dissoc % evidence-keys) entry)]
    (cond
      (empty? entry)                              r
      (contains? own :evidence/model-gateway)     r
      (result/ok? r)                              (update r :data swap)
      :else                                       (result/map-err r #(update % :data swap)))))

(defn- ^{:stratum 1} with-left
  "`r`, a release's failure, with what `gateways` still records for this
   launch (`left`) under :gateway-left, when a record is left. An ok
   result, or nil, is `r`."
  [r gateways container-name attempt]
  (if-let [what (when (and (some? r) (not (result/ok? r))) (left gateways container-name attempt))]
    (result/map-err r #(assoc-in % [:data :gateway-left] what))
    r))

(defn- ^{:stratum 1} attaching-left-on-throw
  "(release!), whose throw is rethrown unchanged, with the failure in hand
   before it (`before`, nil for none) attached (`attach-outcome!`) and
   what is left (`left`) under its :gateway-left, so the acquire's failure
   keeps the first release's evidence and what it left. With no failure
   before it, a release failure carries what is left; with neither,
   nothing is attached."
  [before gateways container-name attempt release!]
  (try+ (release!)
        (catch Object _
          (let [what    (left gateways container-name attempt)
                failure (or before
                            (when what
                              (result/err :egress/gateway-release-failed (messages/t :gateway/release-threw))))]
            (when failure
              (attach-outcome! (:throwable &throw-context)
                               (cond-> failure
                                 what (result/map-err #(assoc-in % [:data :gateway-left] what))))))
          (throw+))))

(defn ^{:stratum 1} late-release!
  "Releases `environment-id`, an acquire that finished after its caller
   stopped waiting (its deadline or an interrupt), which no caller holds, with `release!` (no arguments). A release that
   fails, or throws, is logged with its code or class and what it left
   (`left`), which holds no secret; a failed one adds `:capsule-released?
   false` when its capsule was not removed either, as does a thrown one
   whose attached capsule result (`attached-outcomes`) says
   `:released? false`. An ok release whose
   capsule was not removed (`:released? false`) is logged with that flag.
   The result is unchanged. A throw is then
   rethrown, which on the deadline path ends with the body's thread; its
   log runs through `cleanup/after-failure!`, so a log that throws is
   suppressed onto it and never replaces it."
  [logger gateways environment-id release!]
  (let [logged! (fn [data]
                  (log/warn logger :dag-executor :oci/late-release-failed
                            {:message (messages/t :oci/late-release-failed {:environment-id environment-id})
                             :data    (assoc data
                                             :environment-id environment-id
                                             :gateway-left (left gateways environment-id nil))}))
        r       (try+ (release!)
                      (catch Object _
                        (let [t (:throwable &throw-context)]
                          (cleanup/after-failure!
                           t #(logged! (cond-> {:exception-class (.getName (class t))}
                                         (some (fn [o] (false? (get-in o [:data :released?]))) (attached-outcomes t))
                                         (assoc :capsule-released? false)))))))]
    (cond
      (not (result/ok? r))                    (logged! (cond-> {:code (get-in r [:error :code])}
                                                         (false? (get-in r [:error :data :capsule :released?]))
                                                         (assoc :capsule-released? false)))
      (false? (get-in r [:data :released?]))  (logged! {:released? false}))
    r))

(defn ^{:stratum 1} start!
  "Starts `launch`'s sidecar (`sidecar/start!`), the image build bounded by
   `image-wait-ms`, and records it in `gateways` under the capsule's name
   before the capsule exists. A start whose own removal failed, returned
   or thrown, leaves its `:release-record`, a thrown one anywhere in the
   throw's suppressed tree (`tree-data`), which is recorded the same
   way unless another record holds the name, so a release can try it again.
   Ok nil without a launch."
  [descriptor gateways launch image-wait-ms]
  (if-not launch
    (result/ok nil)
    (let [capsule-name (:container-name launch)
          r (try+ (sidecar/start! descriptor (assoc launch :image-wait-ms image-wait-ms))
                  (catch Object _
                    (keep-left-record! gateways capsule-name
                                       (first (tree-data (:throwable &throw-context) :release-record)))
                    (throw+)))]
      (if (result/ok? r)
        (swap! gateways assoc capsule-name (:data r))
        (keep-left-record! gateways capsule-name (get-in r [:error :data :release-record])))
      r)))

(defn ^{:stratum 1} gateway-env-config
  "env-config with the keys `launch/build-launch-plan` reads for a launch
   whose gateway serves the credential (§5.8.3): every credential name
   the backend reads, the capsule's gateway URL and token, the gateway's
   host name, the runtime's NO_PROXY, and the declared provider
   selectors. Its :env loses every credential name the backend reads, so
   the env-config the gate, the capsule and the record see carries no
   credential value, whichever env the value came from."
  [env-config {:keys [resolved sidecar token]} process-env]
  (assoc env-config
         :env                            (apply dissoc (normalize-env (get env-config :env {}))
                                                (:credential-names resolved))
         :model-gateway/credential-names (:credential-names resolved)
         :model-gateway/capsule-env      (gateway/capsule-env resolved sidecar token)
         :model-gateway/no-proxy         [sidecar]
         :model-gateway/runtime-no-proxy (runtime-no-proxy process-env)
         :model-gateway/provider-env     (get-in resolved [:declaration :provider-env])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} rollback-release!
  "`release!` for a failed acquire's rollback, whose caller has no
   environment id to release again: a release that fails is tried once
   more, keeping the first one's evidence, and one that fails again
   carries what it left (`left`) under `:gateway-left`, when a record is
   left. A throw is not
   retried: it is rethrown with the first release's failure, when there
   was one, and what is left attached (`attaching-left-on-throw`). The
   caller runs it out of reach of an interrupt."
  [descriptor gateways container-name attempt]
  (let [release-once! #(release! descriptor gateways container-name attempt)
        once (attaching-left-on-throw nil gateways container-name attempt release-once!)
        r    (if (or (nil? once) (result/ok? once))
               once
               (if-let [again (attaching-left-on-throw once gateways container-name attempt release-once!)]
                 (with-evidence-of again once)
                 once))]
    (with-left r gateways container-name attempt)))

(defn ^{:stratum 2} prepare
  "What the acquisition of capsule `container-name`, launch `attempt`,
   needs for env-config's :model-gateway/backend, before anything exists.
   Without the key: ok `{:env-config env-config}`, unchanged. With it,
   whatever its value, nil and false included: ok
   `{:env-config e :launch l}`, `e` the env-config the security gate
   checks (`gateway-env-config`), which names the agent backend prepare
   checked under :agent-backend, and `l` what `start!` takes, with a new
   token; or the first refusal, each check run only once those before it
   pass, in §5.8.9 step 1's order: a value that is not a backend's
   keyword, an agent backend (`launch/agent-backend`) other than it, whose
   CLI would read a credential the gateway does not serve, an executor that
   keeps no gateway records, the profile's capabilities, its topology
   (`:none` and `:full` refused), `resolve-gateway`'s, then the sidecar's
   lifetime: `:egress/gateway-unbounded` for a launch with no time limit
   (`launch/with-launch-time-limit`, read at `now-ms`) or one that gives
   no positive lifetime (`gateway/lifetime-ms`), then the runtime's live
   facts (`check-qualified`), read only once every earlier check passes.
   Otherwise `l` holds that
   lifetime under :lifetime-ms. `process-env` is miniforge's own env."
  [descriptor gateways runtime-facts container-name attempt env-config process-env now-ms]
  (if (contains? env-config :model-gateway/backend)
    (let [backend  (:model-gateway/backend env-config)
          profile  (topology/launch-profile env-config)
          named    (delay (if (keyword? backend)
                            (result/ok nil)
                            (result/err :egress/credential-not-substitutable
                                        (messages/t :gateway/backend-unnamed {:type (backend-label backend)})
                                        {:backend-type (backend-label backend)})))
          agent    (delay (launch/agent-backend env-config))
          matched  (delay (if (= backend @agent)
                            (result/ok nil)
                            (result/err :egress/credential-not-substitutable
                                        (messages/t :gateway/backend-mismatch
                                                    {:backend backend :agent (backend-label @agent)})
                                        {:backend backend :agent-backend (backend-label @agent)})))
          store    (delay (if gateways
                            (result/ok nil)
                            (result/err :egress/gateway-unrecorded
                                        (messages/t :gateway/unrecorded {:backend backend})
                                        {:backend backend})))
          caps     (delay (topology/check-capabilities descriptor profile))
          topo     (delay (topology/topology profile container-name attempt backend))
          resolved (delay (gateway/resolve-gateway backend (get-in llm/backends [backend :gateway])
                                                   (llm/backend-credential-env backend) env-config process-env))
          bounded  (delay (let [limit    (:time-limit-ms (launch/with-launch-time-limit env-config now-ms))
                                lifetime (gateway/lifetime-ms (:data @resolved) limit)]
                            (cond
                              (nil? limit)
                              (result/err :egress/gateway-unbounded (messages/t :gateway/unbounded {:backend backend})
                                          {:backend backend})

                              (not (pos-int? lifetime))
                              (result/err :egress/gateway-unbounded
                                          (messages/t :gateway/lifetime-invalid {:backend backend :limit limit})
                                          {:backend backend :time-limit-ms limit})

                              :else (result/ok lifetime))))
          qualified (delay (check-qualified descriptor profile runtime-facts))]
      (or (some #(let [r @%] (when-not (result/ok? r) r)) [named matched store caps topo resolved bounded qualified])
          (let [token   (gateway/new-token)
                sidecar (gateway/sidecar-name-for container-name)]
            (result/ok {:env-config (gateway-env-config (assoc env-config :agent-backend @agent)
                                                        {:resolved (:data @resolved) :sidecar sidecar :token token}
                                                        process-env)
                        :launch     {:attempt        attempt
                                     :container-name container-name
                                     :topology       (:data @topo)
                                     :resolved       (:data @resolved)
                                     :token          token
                                     :lifetime-ms    (:data @bounded)
                                     :program-files  model-gateway/program-files}}))))
    (result/ok {:env-config env-config})))
