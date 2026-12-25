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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network
  "The per-capsule isolated network of a governed launch whose agent
   credential the model gateway serves (N11-delta-2 §5.8.2, §5.8.9).

   The network is created labeled with the acquisition's ownership id,
   its launch attempt. Removal finds it by that label and then acts on
   its immutable id, never on its name, so a network that replaced it
   under the same name stays. Removal never detaches or removes a
   container: a network another container still uses stays, and release
   reports it. The create options that make a network isolated are
   registry data (`:isolated-network-create`); the rest of the argv is the
   same for every runtime."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container
    :refer [attempt-label]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process
    :refer [default-release-timeout-ms run-runtime-timed]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} isolated-capability
  "The capability a runtime advertises when it can create a network that
   no container outside it can reach (N11-delta-2 §8.1)."
  :network-modes/isolated)

(def ^{:stratum 0} attached-format
  "`network inspect` template listing the names of attached containers."
  "{{range $id, $c := .Containers}}{{$c.Name}} {{end}}")

(defn ^{:stratum 0} network-name-for
  "The isolated network of the capsule named `container-name`, its
   environment id, so release can name it from that id alone."
  [container-name]
  (str container-name "-net"))

(defn- ^{:stratum 0} owned-networks
  "The networks labeled with `attempt`, as a map of name to immutable id,
   or nil when the runtime cannot list them."
  [descriptor attempt]
  (let [r (run-runtime-timed default-release-timeout-ms descriptor
                             "network" "ls" "--no-trunc" "--format" "{{.Name}} {{.ID}}"
                             "--filter" (str "label=" attempt-label "=" attempt))]
    (when (zero? (:exit r))
      (into {} (keep #(let [[n id] (str/split (str/trim %) #"\s+")] (when id [n id])))
            (str/split-lines (:out r))))))

(defn- ^{:stratum 0} list-failed
  "The refusal when the runtime cannot list the attempt's networks."
  [network]
  (result/err :egress/network-remove-failed
              (messages/t :network/list-failed {:network network})
              {:network network}))

(defn ^{:stratum 0} create-network!
  "Creates isolated `network` labeled with `attempt`."
  [descriptor network attempt]
  (let [options (registry/flag (descriptor/kind descriptor) :isolated-network-create)
        r       (apply run-runtime-timed default-release-timeout-ms descriptor
                       (concat ["network" "create"] options
                               ["--label" (str attempt-label "=" attempt) network]))]
    (if (zero? (:exit r))
      (result/ok {:network network})
      (result/err :egress/network-create-failed
                  (messages/t :network/create-failed {:network network :err (str/trim (get r :err ""))})
                  {:network network}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} attached-containers
  "The names of the containers attached to the network with `id`."
  [descriptor id]
  (let [r (run-runtime-timed default-release-timeout-ms descriptor
                             "network" "inspect" "--format" attached-format id)]
    (vec (remove str/blank? (str/split (get r :out "") #"\s+")))))

(defn ^{:stratum 1} check-isolated
  "Ok when the runtime can create an isolated network, else
   `:egress/capability-missing` naming the capability."
  [descriptor]
  (if (descriptor/capable? descriptor isolated-capability)
    (result/ok {})
    (result/err :egress/capability-missing
                (messages/t :network/capability-missing
                            {:kind (descriptor/kind descriptor) :capability isolated-capability})
                {:capability isolated-capability})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} remove-network!
  "Removes `network` when it carries `attempt`'s label, by the id the
   labeled listing gave, never by name: a network created under the same
   name after the listing is another acquisition's and stays. A network
   that does not carry the label, or is gone by the time it is removed,
   stays or counts as released. Ok data: `:released?`, and `:removed`, the
   id this call removed or nil. Fails with `:egress/network-in-use`,
   naming the attached containers, when one still uses it, and with
   `:egress/network-remove-failed` when the runtime cannot list or remove
   it."
  [descriptor network attempt]
  (let [owned (owned-networks descriptor attempt)
        id    (get owned network)]
    (cond
      (nil? owned) (list-failed network)
      (nil? id)    (result/ok {:released? true :removed nil})
      :else
      ;; `network rm` and `network inspect` take an id as well as a name
      ;; (checked on Podman 5.8.3); an id names this network and no later
      ;; one of the same name.
      (let [r     (run-runtime-timed default-release-timeout-ms descriptor "network" "rm" id)
            still (when-not (zero? (:exit r)) (owned-networks descriptor attempt))]
        (cond
          (zero? (:exit r))              (result/ok {:released? true :removed id})
          (nil? still)                   (list-failed network)
          (not (some #{id} (vals still))) (result/ok {:released? true :removed nil})
          :else
          (let [containers (attached-containers descriptor id)]
            (if (seq containers)
              (result/err :egress/network-in-use
                          (messages/t :network/in-use {:network   network
                                                       :containers (str/join ", " containers)})
                          {:network network :containers containers})
              (result/err :egress/network-remove-failed
                          (messages/t :network/remove-failed {:network network})
                          {:network network}))))))))
