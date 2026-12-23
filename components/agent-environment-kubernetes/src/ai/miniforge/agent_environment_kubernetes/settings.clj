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
(ns ai.miniforge.agent-environment-kubernetes.settings
  "Provider settings: which cluster context, which pinned image, which
   RuntimeClass and nodes supply each isolation level, which services run
   beside the workload, and the ceilings. The context is never taken from
   the caller's current kubectl context."
  (:require
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.messages :as msg]
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} defaults-resource "config/agent-environment-kubernetes/provider.edn")

(def ^{:stratum 0} NonBlank [:and :string [:fn (complement str/blank?)]])

(def ^{:stratum 0} PinnedImage
  "An image reference pinned to a sha256 digest and naming its registry: a
   host with a dot or a port, or localhost, so the node's runtime never
   picks one (`library/busybox@sha256:...` names none). Each host label is
   an RFC 1123 label, and each repository path component is nonempty, in
   the OCI distribution grammar. A tag may stand before the digest; the
   digest is what is pulled."
  (let [host-label "[a-z0-9](?:[-a-z0-9]{0,61}[a-z0-9])?"
        path-component "[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*"]
    [:re (re-pattern (str "\\A(?:" host-label "(?:\\." host-label ")+(?::[0-9]+)?|" host-label ":[0-9]+|localhost)"
                          "/" path-component "(?:/" path-component ")*"
                          "(?::[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})?@sha256:[0-9a-f]{64}\\z"))]))

(def ^{:stratum 0} ApiEndpoint
  "One literal IPv4 host and port. No hostnames, ranges or ambiguous leading zeros."
  (let [octet "(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])"]
    [:map {:closed true}
     [:ip [:re (re-pattern (str "\\A(?:" octet "[.]){3}" octet "\\z"))]]
     [:port [:int {:min 1 :max 65535}]]]))

(defn- ^{:stratum 0} unicast?
  "Exclude unspecified, loopback, link-local (including instance metadata),
   multicast and reserved addresses."
  [{:keys [ip]}]
  (and (string? ip) (not (re-find #"^(?:0|127|169[.]254|22[4-9]|2[3-5][0-9])[.]" ip))))

(def ^{:stratum 0} Isolation [:enum :isolation/shared-kernel :isolation/dedicated-kernel])

(def ^{:stratum 0} Limits
  [:map {:closed true}
   [:limits/cpu-millicores pos-int?]
   [:limits/memory-mib pos-int?]
   [:limits/ephemeral-storage-mib pos-int?]])

(def ^{:stratum 0} RoomLimits
  [:map {:closed true}
   [:limits/cpu-millicores pos-int?]
   [:limits/ephemeral-storage-mib pos-int?]
   [:room/max-lease-seconds pos-int?]
   [:room/counts [:map {:closed true}
                  [:pods pos-int?] [:services pos-int?] [:configmaps pos-int?]
                  [:jobs.batch pos-int?] [:deployments.apps pos-int?] [:replicasets.apps pos-int?]]]])

(defn- ^{:stratum 0} room-defaults-fit? [settings]
  (let [defaults (:kubernetes/room-limits settings)
        maximum (:kubernetes/max-limits settings)
        fits? (fn [k] (and (pos-int? (get defaults k)) (pos-int? (get maximum k)) (<= (get defaults k) (get maximum k))))]
    (or (nil? (:kubernetes/room-api settings))
        (and (fits? :limits/cpu-millicores) (fits? :limits/ephemeral-storage-mib)))))

(def ^{:stratum 0} ServiceName
  "A container name other than the workload's, short enough that `tmp-`
   before it is still a volume name."
  [:and [:re #"\A[a-z0-9]([-a-z0-9]{0,57}[a-z0-9])?\z"] [:not= manifests/container-name]])

(def ^{:stratum 0} EnvName
  "An environment variable name Kubernetes accepts on every supported
   version: letters, digits, `-`, `.` and `_`, not starting with a digit."
  [:re #"\A[-._a-zA-Z][-._a-zA-Z0-9]*\z"])

(def ^{:stratum 0} Probe
  "How a service shows it is ready: a command that exits 0 in its
   container, or a TCP port that accepts a connection."
  [:or
   [:map {:closed true} [:probe/exec [:vector {:min 1} [:string {:min 1}]]]]
   [:map {:closed true} [:probe/tcp-port [:int {:min 1 :max 65535}]]]])

(defn- ^{:stratum 0} distinct-service-names?
  [settings]
  (let [names (map :service/name (:kubernetes/services settings))]
    (= (count names) (count (set names)))))

(defn- ^{:stratum 0} dedicated-kernel-names-a-class?
  "A dedicated kernel is never mapped to the node default runtime."
  [settings]
  (let [runtimes (:kubernetes/runtimes settings)]
    (or (not (contains? runtimes :isolation/dedicated-kernel))
        (some? (get-in runtimes [:isolation/dedicated-kernel :runtime/class])))))

(defn- ^{:stratum 0} scale-from-zero-selects-nodes?
  [runtime]
  (let [selector (:runtime/node-selector runtime)]
    (or (not (:runtime/allow-scale-from-zero? runtime))
        (and (map? selector) (boolean (seq selector))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Settings
  "`:kubernetes/runtimes` maps each offered isolation level to its
   RuntimeClass (nil for the node default, never for a dedicated kernel)
   and node selector. It can add exact NoSchedule tolerations for the
   selected pool. With `:runtime/allow-scale-from-zero?`, a scoped runtime
   can submit a pod before its matching nodes exist. An isolation level
   absent from the map is not offered.
   `:kubernetes/services` are containers every environment's pod runs
   beside the workload, each with a readiness probe run on the probe period
   and timeout; an acquire waits up to `:kubernetes/ready-timeout-seconds`
   for all of them. `:kubernetes/cluster-domain` is the DNS domain the
   cluster serves, and a readiness check's call may take
   `:kubernetes/check-grace-ms` past the check's own timeout. A check run in
   a pod of its own runs `:kubernetes/check-image` with
   `:kubernetes/check-limits`, has `:kubernetes/check-start-ms` to start before its timeout
   counts, and is read every `:kubernetes/check-poll-ms`. Set `:kubernetes/room-api` to the
   exact IPv4 addresses and ports of the API Service and its backends to offer keys; a keyed
   lease lasts at most `:room/max-lease-seconds` of `:kubernetes/room-limits`."
  [:and
   [:map {:closed true}
    [:kubernetes/kubectl NonBlank]
    [:kubernetes/kubeconfig {:optional true} NonBlank]
    [:kubernetes/context NonBlank]
    [:kubernetes/worker-egress {:optional true}
     (let [endpoints [:vector {:min 1} [:and ApiEndpoint [:fn unicast?]]]]
       [:map {:closed true} [:gateway endpoints] [:dns endpoints]])]
    [:kubernetes/room-limits {:optional true} RoomLimits]
    [:kubernetes/room-api {:optional true} [:vector {:min 1} ApiEndpoint]]
    [:kubernetes/image PinnedImage]
    [:kubernetes/keep-alive [:vector {:min 1} NonBlank]]
    [:kubernetes/runtimes
     [:map-of Isolation
      [:and
       [:map {:closed true}
        [:runtime/class [:maybe NonBlank]]
        [:runtime/node-selector [:map-of NonBlank :string]]
        [:runtime/allow-scale-from-zero? {:optional true} :boolean]
        [:runtime/tolerations {:optional true}
         [:vector [:map {:closed true}
                   [:key NonBlank]
                   [:operator [:= "Equal"]]
                   [:value :string]
                   [:effect [:= "NoSchedule"]]]]]]
       [:fn scale-from-zero-selects-nodes?]]]]
    [:kubernetes/max-limits Limits]
    [:kubernetes/command-timeout-ms pos-int?]
    [:kubernetes/max-output-bytes pos-int?]
    [:kubernetes/stop-grace-ms pos-int?]
    [:kubernetes/delete-timeout-seconds pos-int?]
    [:kubernetes/ready-timeout-seconds pos-int?]
    [:kubernetes/probe-period-seconds pos-int?]
    [:kubernetes/probe-timeout-seconds pos-int?]
    [:kubernetes/cluster-domain readiness/ClusterDomain]
    [:kubernetes/check-grace-ms pos-int?]
    [:kubernetes/check-image PinnedImage]
    [:kubernetes/check-limits Limits]
    [:kubernetes/check-start-ms pos-int?]
    [:kubernetes/check-poll-ms pos-int?]
    [:kubernetes/services {:optional true} [:vector [:map {:closed true}
                                                     [:service/name ServiceName]
                                                     [:service/image PinnedImage]
                                                     [:service/command {:optional true} [:vector {:min 1} NonBlank]]
                                                     [:service/env {:optional true} [:map-of EnvName :string]]
                                                     [:service/ready Probe]
                                                     [:service/limits Limits]]]]]
   [:fn dedicated-kernel-names-a-class?]
   [:fn distinct-service-names?]
   [:fn room-defaults-fit?]])

(def ^{:stratum 1} defaults
  (delay (:agent-environment-kubernetes/provider (edn/read-string (slurp (io/resource defaults-resource))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} failure
  [settings]
  (when-not (m/validate Settings settings)
    (anomaly/sub-anomaly :invalid-input :anomalies.agent-environment-kubernetes/invalid-settings
                         (msg/t :anomalies.agent-environment-kubernetes/invalid-settings)
                         {:explain (m/explain Settings settings)})))
