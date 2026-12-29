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

   A runtime gets isolated networks only when it advertises the capability
   and its live facts (`runtime-facts`) match the qualification its
   registry entry declares: a static descriptor cannot tell a qualified
   runtime from an unknown version or a rootless one.

   The network is created labeled with the acquisition's ownership id,
   its launch attempt, and with a bridge name of its own. Removal finds it by that label and then acts on
   its immutable id, never on its name, so a network that replaced it
   under the same name stays. Removal never detaches or removes a
   container: a network a container still uses stays, and release reports
   it. Removal lists the containers on the network, running or not, before
   `rm`, because a local Podman (5.8.3) refuses `network rm <name>` for a
   network in use but removes it on `network rm <id>`, out from under its
   containers. The options that make a network isolated, name its bridge
   and qualify the runtime are registry data; the rest of the argv is the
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

(defn ^{:stratum 0} network-name-for
  "The isolated network of the capsule named `container-name`, its
   environment id, so release can name it from that id alone."
  [container-name]
  (str container-name "-net"))

(defn ^{:stratum 0} bridge-name-for
  "The bridge name of the network with `role` (one letter) for launch
   `attempt`: at most 13 characters, within Linux's 15. The runtime never
   allocates such a name, so a new network cannot inherit the state of a
   removed one's bridge (N11-delta-2 §5.8.2)."
  [attempt role]
  (let [hex (str/replace (str attempt) "-" "")]
    (str "mf" role (subs hex 0 (min 10 (count hex))))))

(defn- ^{:stratum 0} version-parts
  "The numeric parts of release version `v`, or nil unless `v` is only
   dot-separated numbers. Only release builds were qualified, so a
   prerelease or build suffix (`5.8.3-dev`, `5.9.0-rc.1`, `5.8.3+1`) gives
   nil, whatever its numeric part. Distro packages print the plain release:
   Fedora CoreOS 44's podman-5.8.3-1 package prints 5.8.3."
  [v]
  (when (re-matches #"\d+(?:\.\d+)*" (str v))
    (mapv parse-long (str/split (str v) #"\."))))

(defn- ^{:stratum 0} unqualified
  "The refusal for a runtime whose `fact` keeps it from isolated networks,
   with catalog text `message-key` given `expected`."
  [descriptor message-key fact value expected]
  (result/err :egress/runtime-unqualified
              (messages/t message-key {:kind (descriptor/kind descriptor) :fact (name fact)
                                       :value value :expected expected})
              {:fact fact :value value}))

(defn ^{:stratum 0} read-runtime-facts
  "The live facts the registry's `:isolated-network-qualified` entry
   names, read with one `info` call within TIMEOUT-MS, as {:facts map}, a
   map of field to string, or nil when the runtime declares none or its
   output does not parse; with :timed-out? true as well when that bound
   stopped the call."
  [descriptor timeout-ms]
  (if-let [{:keys [info-format fields]} (registry/flag (descriptor/kind descriptor)
                                                       :isolated-network-qualified)]
    (let [r      (run-runtime-timed timeout-ms descriptor "info" "--format" info-format)
          values (str/split (str/trim (get r :out "")) #"\|" -1)]
      (cond-> {:facts (when (and (zero? (:exit r)) (= (count fields) (count values)))
                        (zipmap fields values))}
        (:timed-out? r) (assoc :timed-out? true)))
    {:facts nil}))

(defn ^{:stratum 0} kept-once-read
  "A deref-able of `read!` (no arguments) that keeps its first non-nil
   result and returns it from then on. A nil result, a read that failed,
   is not kept, so the next deref reads again. A deref that finds nothing
   kept reads under a lock, so concurrent derefs make one read and share
   it; a deref waiting on that lock waits as long as the read takes, and
   an interrupt ends its wait with InterruptedException."
  [read!]
  (let [kept (atom nil)
        lock (java.util.concurrent.locks.ReentrantLock.)]
    (reify clojure.lang.IDeref
      (deref [_]
        (or @kept
            (do (.lockInterruptibly lock)
                (try
                  (or @kept
                      (let [r (read!)]
                        (when (some? r) (reset! kept r))
                        r))
                  (finally (.unlock lock)))))))))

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

(defn- ^{:stratum 0} in-use
  "The refusal while `containers` still use `network`."
  [network containers]
  (result/err :egress/network-in-use
              (messages/t :network/in-use {:network network :containers (str/join ", " containers)})
              {:network network :containers containers}))

(defn- ^{:stratum 0} remove-failed
  "The refusal when the runtime keeps `network`, owned and with no
   container seen on it."
  [network]
  (result/err :egress/network-remove-failed
              (messages/t :network/remove-failed {:network network})
              {:network network}))

(defn ^{:stratum 0} create-network!
  "Creates `network` with bridge name `bridge`, labeled with `attempt`, and
   the options of the registry flag keys `create` (as
   `gateway-topology/topology` names them, `:isolated-network-create`
   among them), within TIMEOUT-MS (`default-release-timeout-ms` when not
   given). A create that bound stops is a :timeout failure; the runtime
   may still have made the network, which carries the attempt's label."
  ([descriptor network bridge attempt create]
   (create-network! descriptor network bridge attempt create default-release-timeout-ms))
  ([descriptor network bridge attempt create timeout-ms]
   (let [kind    (descriptor/kind descriptor)
         options (concat (mapcat #(registry/flag kind %) create)
                         (some-> (registry/flag kind :network-bridge-name) (concat [bridge])))
         r       (apply run-runtime-timed timeout-ms descriptor
                        (concat ["network" "create"] options
                                ["--label" (str attempt-label "=" attempt) network]))]
     (cond
       (zero? (:exit r))
       (result/ok {:network network})

       (:timed-out? r)
       (result/err :timeout (messages/t :network/create-timeout {:network network :ms timeout-ms})
                   {:network network :timeout-ms timeout-ms})

       :else
       (result/err :egress/network-create-failed
                   (messages/t :network/create-failed {:network network :err (str/trim (get r :err ""))})
                   {:network network})))))

(defn- ^{:stratum 0} attached-containers
  "The names of the containers on the network with `id`, created, running
   or stopped, or nil when the listing fails: an attachment that cannot be
   read is never read as none. `network inspect`'s `.Containers` names only
   running ones, and Podman's `network rm <id>` also removes a network a
   created or stopped container is configured on, which then cannot start."
  [descriptor id]
  (let [r (run-runtime-timed default-release-timeout-ms descriptor
                             "ps" "-a" "--filter" (str "network=" id) "--format" "{{.Names}}")]
    (when (zero? (:exit r))
      (vec (remove str/blank? (str/split (get r :out "") #"\s+"))))))

(defn ^{:stratum 0} connect!
  "Attaches the container `container` to `network`: the capsule joins its
   gateway network after `run`, on the runtime's default network
   (§5.8.2). The argv is the same for every runtime that advertises
   `:network-attach`, which `gateway-topology/check-capabilities` checks."
  [descriptor network container]
  (let [r (run-runtime-timed default-release-timeout-ms descriptor "network" "connect" network container)]
    (if (zero? (:exit r))
      (result/ok {:network network})
      (result/err :egress/network-attach-failed
                  (messages/t :network/attach-failed
                              {:network network :container container :err (str/trim (get r :err ""))})
                  {:network network :container container}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} runtime-facts
  "The facts `read-runtime-facts` reads within `default-release-timeout-ms`,
   nil when it read none. A caller keeps a successful read
   (`kept-once-read`) and passes it to `check-isolated`."
  [descriptor]
  (:facts (read-runtime-facts descriptor default-release-timeout-ms)))

(defn ^{:stratum 1} at-least?
  "True when release version `v` is `floor` or later. False when either is
   not a release version (`version-parts`)."
  [v floor]
  (let [a (version-parts v) b (version-parts floor) n (max (count a) (count b))
        pad #(into % (repeat (- n (count %)) 0))]
    (boolean (and a b (not (neg? (compare (pad a) (pad b))))))))

(defn- ^{:stratum 1} relisted
  "The release of the owned network `id` that a container listing or an
   `rm` left in place, from the attempt's networks listed again: released,
   removing nothing, once `id` is no longer among them; `list-failed` when
   the listing fails; else `(still)`."
  [descriptor network attempt id still]
  (let [owned (owned-networks descriptor attempt)]
    (cond
      (nil? owned)                    (list-failed network)
      (not (some #{id} (vals owned))) (result/ok {:released? true :removed nil})
      :else                           (still))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-isolated
  "Ok when the runtime advertises isolated networks and its `facts`
   (`runtime-facts`) match its registry qualification: each field but
   `:version` holds one of its `:accepted` values (a field with none
   fails), and `:version` is a release at least `:min-version`. Else
   `:egress/capability-missing`,
   or `:egress/runtime-unqualified` naming the fact that failed; facts
   that could not be read fail as the fact `:info`."
  [descriptor facts]
  (let [q      (registry/flag (descriptor/kind descriptor) :isolated-network-qualified)
        failed (first (remove #(contains? (get-in q [:accepted %]) (get facts %))
                              (remove #{:version} (:fields q))))]
    (cond
      (not (descriptor/capable? descriptor isolated-capability))
      (result/err :egress/capability-missing
                  (messages/t :network/capability-missing
                              {:kind (descriptor/kind descriptor) :capability isolated-capability})
                  {:capability isolated-capability})

      (or (nil? q) (nil? facts))
      (result/err :egress/runtime-unqualified
                  (messages/t :network/facts-unreadable {:kind (descriptor/kind descriptor)})
                  {:fact :info})

      failed
      (unqualified descriptor :network/unqualified failed (get facts failed)
                   (str/join ", " (sort (get-in q [:accepted failed]))))

      (nil? (version-parts (:version facts)))
      (unqualified descriptor :network/not-release :version (:version facts) (:min-version q))

      (not (at-least? (:version facts) (:min-version q)))
      (unqualified descriptor :network/too-old :version (:version facts) (:min-version q))

      :else (result/ok {}))))

(defn ^{:stratum 2} remove-network!
  "Removes `network` when it carries `attempt`'s label, by the id the
   labeled listing gave, never by name: a network created under the same
   name after the listing is another acquisition's and stays. A network
   that does not carry the label, or is gone by the time it is removed,
   stays or counts as released. Ok data: `:released?`, and `:removed`, the
   id this call removed or nil. Fails with `:egress/network-in-use`,
   naming the attached containers, when one still uses it, and with
   `:egress/network-remove-failed` when the runtime cannot list it, list
   its containers or remove it.

   It lists the network's containers before `rm` and removes nothing while
   one is on it, or when that listing fails and the network is still there.
   A container that attaches between the listing and the `rm` is not
   seen, and a Podman `rm` by id then removes the network from under it.
   Only the acquisition that created the network attaches containers to
   it, during its acquire, which ends before its release."
  [descriptor network attempt]
  (let [owned (owned-networks descriptor attempt)
        id    (get owned network)]
    (cond
      (nil? owned) (list-failed network)
      (nil? id)    (result/ok {:released? true :removed nil})
      :else
      ;; On Podman 5.8.3, `network rm` and `ps --filter network=` take an id
      ;; as well as a name, and an id names this network and no later one of
      ;; the same name. `network rm <id>` does not refuse a network with a
      ;; container on it, so the container listing comes first.
      (let [attached (attached-containers descriptor id)]
        (cond
          (nil? attached) (relisted descriptor network attempt id #(remove-failed network))
          (seq attached)  (in-use network attached)
          :else
          (let [r (run-runtime-timed default-release-timeout-ms descriptor "network" "rm" id)]
            (if (zero? (:exit r))
              (result/ok {:released? true :removed id})
              (relisted descriptor network attempt id
                        #(let [now (attached-containers descriptor id)]
                           (if (seq now) (in-use network now) (remove-failed network)))))))))))
