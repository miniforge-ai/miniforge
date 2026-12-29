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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-topology
  "The model gateway's networks for a launch's network profile (N11-delta-2
   §5.8.2), as data the sidecar lifecycle runs: which networks to create
   with which registry options, which the sidecar and the capsule join,
   and which the gateway binds. `:none` and `:full` are refused, and a
   profile's capabilities are checked, before anything exists.

   Only `:standard` has a topology here. `:restricted` needs
   `:network-modes/internal`, which no runtime advertises until Test
   Obligation 1 passes on it, so its launch fails closed at
   `check-capabilities`; §5.8.2's `:restricted` topology lands with the
   change that qualifies internal networks."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway :as gateway]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.result :as result]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} profile-capabilities
  "The capabilities a gateway launch needs under each profile it allows
   (§8.1). `:network-modes/isolated` is also checked against the runtime's
   measured facts (`network/check-isolated`)."
  {:standard   [:network-modes/isolated :network-attach]
   :restricted [:network-modes/internal :network-modes/isolated :network-attach]})

(defn ^{:stratum 0} launch-profile
  "The network profile of a governed launch: `:standard` when it gives none
   (§1 item 1)."
  [env-config]
  (get env-config :network-profile :standard))

(defn- ^{:stratum 0} refusal
  [code message-key params]
  (result/err code (messages/t message-key params) params))

(defn ^{:stratum 0} expected-names
  "Every resource name a gateway beside `container-name` can have: what
   release looks for when it has no record (§5.8.9)."
  [container-name]
  [(gateway/sidecar-name-for container-name)
   (network/network-name-for container-name)])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} topology
  "Ok, the gateway's networks under `profile` for the capsule
   `container-name` and launch `attempt`: :networks to create, each with
   its :name, :bridge and :create, the registry flag keys of its options;
   the :sidecar-networks; and the :capsule-attach networks the capsule
   joins after `run` on the runtime's default network. `:none` is
   `:egress/gateway-needs-network` and `:full`, or a profile with no
   topology, `:egress/profile-forbidden`. `check-capabilities` refuses
   `:restricted` first. `backend` is how the `:none` refusal names the
   backend, which `prepare` gives as `backend-label`'s name."
  [profile container-name attempt backend]
  (let [net (network/network-name-for container-name)]
    (case profile
      :standard
      (result/ok {:networks         [{:name   net
                                      :bridge (network/bridge-name-for attempt "g")
                                      :create [:isolated-network-create :gateway-route-metric]}]
                  :sidecar-networks [net]
                  :capsule-attach   [net]})

      :none
      (refusal :egress/gateway-needs-network :gateway/needs-network {:backend backend})

      (refusal :egress/profile-forbidden :gateway/profile-forbidden {:profile profile}))))

(defn ^{:stratum 1} check-capabilities
  "Ok when `descriptor` advertises every capability `profile` needs, else
   `:egress/capability-missing` naming the first it lacks."
  [descriptor profile]
  (if-let [missing (first (remove #(descriptor/capable? descriptor %) (get profile-capabilities profile)))]
    (refusal :egress/capability-missing :gateway/capability-missing
             {:kind (descriptor/kind descriptor) :capability missing :profile profile})
    (result/ok {})))
