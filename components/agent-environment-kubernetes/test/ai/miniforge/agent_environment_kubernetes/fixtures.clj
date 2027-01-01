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
(ns ai.miniforge.agent-environment-kubernetes.fixtures
  "Settings, targets, requests and a scripted kubectl for provider tests."
  (:require
   [ai.miniforge.agent-environment-kubernetes.enforcement :as enforcement]
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} kata "kata-test")

(def ^{:stratum 0} kata-nodes {"sandbox.example/kata" "true"})

(def ^{:stratum 0} workload-pool-toleration
  "The exact match required by the fixture's tainted workload pool."
  {:key "sandbox.example/pool" :operator "Equal" :value "workloads" :effect "NoSchedule"})

(def ^{:stratum 0} uid "The environment namespace's own UID." "ns-uid-1")

(def ^{:stratum 0} cluster-uid "The UID of the fixture cluster's kube-system namespace." "cluster-uid-1")

(def ^{:stratum 0} other-cluster-uid "The UID of another cluster's kube-system namespace." "cluster-uid-2")

(def ^{:stratum 0} server "The API server the fixture context names." "https://a.cluster.example:6443")

(def ^{:stratum 0} other-server "The API server of the cluster a retargeted context names." "https://b.cluster.example:6443")

(def ^{:stratum 0} stale-profile
  "A profile hash other than the one any fixture settings give: a namespace
   made under older settings."
  "stale-profile")

(def ^{:stratum 0} other-uid
  "The UID of a namespace recreated under the environment's name."
  "ns-uid-2")

(def ^{:stratum 0} namespace-name "mf-env-0123456789abcdef01234567")

(def ^{:stratum 0} generation 1)

(def ^{:stratum 0} delete-timeout-seconds 5)

(def ^{:stratum 0} applied-digest
  "The parameter digest the enforcing runner's pod policy reads before a
   parameter is applied through it."
  "digest-applied")

(def ^{:stratum 0} request
  {:environment/tenant-id #uuid "00000000-0000-0000-0000-00000000000a"
   :environment/run-id #uuid "00000000-0000-0000-0000-00000000000b"
   :environment/task-id #uuid "00000000-0000-0000-0000-00000000000c"
   :environment/isolation :isolation/dedicated-kernel
   :environment/limits {:limits/cpu-millicores 500 :limits/memory-mib 512 :limits/ephemeral-storage-mib 1024}})

(def ^{:stratum 0} unsent
  "What the boundary returns for a call it refused before starting kubectl,
   its operation's deadline having passed: nothing reached the API server."
  (anomaly/sub-anomaly :timeout :anomalies.agent-environment-kubernetes/operation-deadline-passed "deadline passed" {}))

(def ^{:stratum 0} kubectl-interrupted
  "What the boundary returns for a call the thread's interrupt stopped, the interrupt set again."
  (anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/kubectl-interrupted "interrupted" {}))

(defn ^{:stratum 0} with-interrupt
  "`(f)`'s value and whether it left the thread's interrupt set, which is then cleared."
  [f]
  (try [(f) (Thread/interrupted)] (finally (Thread/interrupted))))

(defn ^{:stratum 0} result [exit out] {:kubectl/exit exit :kubectl/out out :kubectl/err ""})

(defn ^{:stratum 0} remote-exit
  "What kubectl exec returns when the command itself exited with nonzero
   `exit`, its stderr `err`: kubectl appends its own closing line."
  [exit err]
  {:kubectl/exit exit :kubectl/out "" :kubectl/err (str err "command terminated with exit code " exit "\n")})

(defn ^{:stratum 0} failed-with
  "A kubectl call that exited nonzero with `err`."
  [err]
  {:kubectl/exit 1 :kubectl/out "" :kubectl/err err})

(def ^{:stratum 0} pod
  "The workload pod's name for the fixture namespace UID."
  "workload-ns-uid-1")

(defn ^{:stratum 0} listing
  "The namespace read's List on the cluster whose kube-system UID is
   `cluster`: kube-system and, when given, the namespace's `metadata`."
  [cluster metadata]
  (let [item (fn [m] {:kind "Namespace" :apiVersion "v1" :metadata m})
        items (cond-> [(item {:name handle/cluster-namespace :uid cluster})]
                metadata (conj (item metadata)))]
    (json/generate-string {:kind "List" :apiVersion "v1" :items items})))

(def ^{:stratum 0} service-image
  "A digest-pinned image for declared services."
  "registry.example.com/service@sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb")

(def ^{:stratum 0} service-limits
  {:limits/cpu-millicores 100 :limits/memory-mib 128 :limits/ephemeral-storage-mib 64})

(defn ^{:stratum 0} pod-json
  "What `kubectl get pod -o json` prints for a Running pod labelled
   `isolation` on `runtime-class` whose Ready condition has `ready`, with
   `containers` (name to ready) in its status: by default the workload,
   ready as the condition says."
  ([isolation runtime-class ready] (pod-json isolation runtime-class ready {"workload" (= "True" ready)}))
  ([isolation runtime-class ready containers]
   (json/generate-string {:metadata {:labels {:miniforge.ai/isolation isolation}}
                          :spec (cond-> {} runtime-class (assoc :runtimeClassName runtime-class))
                          :status {:phase "Running"
                                   :conditions [{:type "Ready" :status ready}]
                                   :containerStatuses (mapv (fn [[n r]] {:name n :ready r :state {:running {}}}) containers)}})))

(def ^{:stratum 0} exec-format-error
  "The termination message under FallbackToLogsOnError of a container whose
   image was built for another architecture: its log's tail, here with a
   secret the workload printed first."
  "DB_PASSWORD=fixture-secret\nexec /app: exec format error\n")

(def ^{:stratum 0} service-ip "A Service's cluster IP, from the documentation range." "198.51.100.7")

(def ^{:stratum 0} admission-refusal "pods \"agent-x\" is forbidden: violates PodSecurity \"restricted:latest\"")

(def ^{:stratum 0} quota-refusal "pods \"seed-x\" is forbidden: exceeded quota: room")

(def ^{:stratum 0} replica-refusal "pods \"cache-2\" is forbidden: exceeded quota: room")

(def ^{:stratum 0} surge-refusal "pods \"edge-x\" is forbidden: exceeded quota: edge")

(def ^{:stratum 0} intake-refusal "pods \"intake-x\" is forbidden: exceeded quota: intake")

(def ^{:stratum 0} drain-refusal "pods \"drain-x\" is forbidden: exceeded quota: drain")

(def ^{:stratum 0} uncounted-refusal "pods \"tally-x\" is forbidden: exceeded quota: tally")

(def ^{:stratum 0} ready-conditions [{:type "Ready" :status "True"}])

(def ^{:stratum 0} deleted-at "When a deleted pod's grace period began." "2026-12-11T10:00:00Z")

(defn- ^{:stratum 0} crash-looping
  "A pod status whose one container, `app`, waits to restart after its last run ended with `message`."
  [message]
  {:containerStatuses [{:name "app"
                        :state {:waiting {:reason "CrashLoopBackOff"}}
                        :lastState {:terminated {:reason "Error" :exitCode 255 :message message}}}]})

(defn- ^{:stratum 0} controlled-by [kind owner-uid] [{:kind kind :uid owner-uid :controller true}])

(defn- ^{:stratum 0} failed-create [uid message]
  {:kind "Event" :reason "FailedCreate" :involvedObject {:uid uid} :message message})

(defn ^{:stratum 0} pod-create?
  "True for the call creating the workload pod; the namespace create sends
   the same arguments, so only the manifest body tells them apart."
  [args stdin]
  (and (= "create" (first args)) (= "Pod" (:kind (json/parse-string stdin true)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} namespace-metadata
  "A namespace's metadata with `ns-uid` and the fixture generation, and the
   `isolation` label and `profile` annotation when given."
  [ns-uid isolation profile]
  (let [labels (cond-> {:miniforge.ai/lease-generation (str generation)} isolation (assoc :miniforge.ai/isolation isolation))]
    (cond-> {:name namespace-name :uid ns-uid :labels labels}
      profile (assoc :annotations {handle/profile-annotation profile}))))

(defn ^{:stratum 1} created
  "What `kubectl create -o json` answers for a namespace given `ns-uid`."
  [ns-uid]
  (result 0 (json/generate-string {:metadata {:uid ns-uid}})))

(defn ^{:stratum 1} target-with
  "The fixture target with UID `uid`."
  [uid]
  {:target/namespace namespace-name :target/uid uid :target/generation generation})

(defn ^{:stratum 1} scripted
  "A runner answering by the first kubectl argument words; unmatched calls
   succeed with no output. Records every call in `calls`."
  [calls answers]
  (fn [args stdin]
    (swap! calls conj {:args args :stdin stdin})
    (or (some (fn [[prefix answer]] (when (= prefix (take (count prefix) args)) answer)) answers)
        (result 0 ""))))

(defn ^{:stratum 1} interrupting
  "The runner `run` as the boundary answers on an interrupted thread: a call
   made with the interrupt set, or one `interrupts?` names by its arguments,
   answers `kubectl-interrupted` with the interrupt set and never reaches `run`."
  [run interrupts?]
  (fn [settings args stdin]
    (cond
      (.isInterrupted (Thread/currentThread)) kubectl-interrupted
      (interrupts? args) (do (.interrupt (Thread/currentThread)) kubectl-interrupted)
      :else (run settings args stdin))))

(def ^{:stratum 1} services
  "Two declared services: one probed by a command, with a command and
   environment variables given out of name order, and one probed by TCP."
  [{:service/name "db" :service/image service-image :service/command ["db" "--listen"]
    :service/env {"Z_MODE" "test" "A_USER" "agent"} :service/ready {:probe/exec ["db-ready"]} :service/limits service-limits}
   {:service/name "cache" :service/image service-image :service/ready {:probe/tcp-port 6379} :service/limits service-limits}])

(def ^{:stratum 1} not-found (failed-with "Error from server (NotFound): namespaces \"x\" not found"))

(def ^{:stratum 1} absent-read
  "What the namespace read answers for a namespace that does not exist."
  (result 0 (listing cluster-uid nil)))

(def ^{:stratum 1} unreachable
  "What kubectl prints when it cannot reach the API server at all."
  (failed-with "Unable to connect to the server: dial tcp 127.0.0.1:6443: connect: connection refused"))

(defn ^{:stratum 1} refusal [reason] (failed-with (str "Error from server (" reason "): refused")))

(def ^{:stratum 1} policy-refusal
  "What kubectl prints when an admission policy refuses a create, as seen on kind."
  (failed-with (str "The rolebindings \"x\" is invalid: : ValidatingAdmissionPolicy 'p' with binding 'p' "
                    "denied request: the provider may bind only its pod access role")))

(defn ^{:stratum 1} settings
  "Defaults plus a test context, with `:isolation/dedicated-kernel` mapped
   to the `kata` RuntimeClass on `kata-nodes`."
  []
  (-> (kubernetes/default-settings)
      (assoc :kubernetes/context "kind-test")
      (assoc-in [:kubernetes/runtimes :isolation/dedicated-kernel]
                {:runtime/class kata :runtime/node-selector kata-nodes})))

(defn ^{:stratum 1} probe-refusal
  "The pod policy's refusal of the parameter probe on a parameter whose
   digest is `digest`, or, with none, its plain message."
  [digest]
  (failed-with (str "The pods \"probe-x1\" is invalid: : ValidatingAdmissionPolicy 'miniforge-agent-environment-provider-pods'"
                    " with binding 'miniforge-agent-environment-provider-pods' denied request: "
                    "the provider may create no pod labelled as a parameter probe"
                    (when digest (str "; this policy reads the placement parameter with digest " digest)))))

(def ^{:stratum 1} namespace-items
  "A namespace as kubectl lists it: a Deployment mid-rollout, an old pod
   still ready beside two new ones, one that cannot start and one once
   killed for memory, with a sidecar now ready and an init container that
   succeeded, each after an exec format error; a Deployment whose one ready
   pod is being deleted beside its unready replacement; a Deployment whose
   new pod is ready while its old pod still crash-loops on exec format
   error; a StatefulSet whose controller has not seen its latest spec and
   whose replicas are left to the default of 1; a StatefulSet with a ready
   pod at an old revision, short of a pod admission refused; a DaemonSet at
   template generation 2 though its spec is at 3, one node holding a ready
   old pod and an unready new one, another a ready new pod, and short of a
   pod for a third node; a DaemonSet its controller has not seen, its
   first status all zeros; a DaemonSet on one node whose new pod admission
   refused while the old one stays ready, no updated count in its status; pods no controller owns, the provider's
   own among them, one being deleted, one whose container exited non-zero
   after an exec format error, and one tied to a StatefulSet by a
   reference that does not name it controller; six Jobs, a failed one, a
   running one and one that succeeded on a retry each with a pod showing
   exec format error; Services of every shape; and refusals both current
   and stale."
  [{:kind "Deployment" :metadata {:name "api" :uid "d1" :generation 2 :annotations {:deployment.kubernetes.io/revision "2"}}
    :spec {:replicas 2} :status {:observedGeneration 2}}
   {:kind "ReplicaSet" :metadata {:name "api-0" :uid "r0" :ownerReferences (controlled-by "Deployment" "d1")
                                  :annotations {:deployment.kubernetes.io/revision "1"}}
    :spec {:replicas 0} :status {:replicas 1}}
   {:kind "ReplicaSet" :metadata {:name "api-1" :uid "r1" :ownerReferences (controlled-by "Deployment" "d1")
                                  :annotations {:deployment.kubernetes.io/revision "2"}}
    :spec {:replicas 2} :status {:replicas 2}}
   {:kind "Pod" :metadata {:name "api-0-a" :ownerReferences (controlled-by "ReplicaSet" "r0")} :status {:conditions ready-conditions}}
   {:kind "Pod" :metadata {:name "api-1-a" :ownerReferences (controlled-by "ReplicaSet" "r1")} :spec {:nodeName "node-a"}
    :status {:conditions [{:type "Ready" :status "False"}]
             :containerStatuses [{:name "api" :state {:waiting {:reason "CrashLoopBackOff" :message "back-off 10s"}}
                                  :lastState {:terminated {:reason "Error" :exitCode 255 :message exec-format-error}}}]}}
   {:kind "Pod" :metadata {:name "api-1-b" :ownerReferences (controlled-by "ReplicaSet" "r1")} :spec {:nodeName "node-b"}
    :status {:conditions ready-conditions
             :initContainerStatuses [{:name "init" :state {:terminated {:reason "Completed" :exitCode 0}}
                                      :lastState {:terminated {:reason "Error" :exitCode 255 :message exec-format-error}}}]
             :containerStatuses [{:name "api" :state {:running {}}
                                  :lastState {:terminated {:reason "OOMKilled" :exitCode 137 :message "out of memory"}}}
                                 {:name "sidecar" :ready true :state {:running {}}
                                  :lastState {:terminated {:reason "Error" :exitCode 255 :message exec-format-error}}}]}}
   {:kind "Deployment" :metadata {:name "web" :uid "d2" :generation 1 :annotations {:deployment.kubernetes.io/revision "1"}}
    :spec {:replicas 1} :status {:observedGeneration 1}}
   {:kind "ReplicaSet" :metadata {:name "web-1" :uid "r2" :ownerReferences (controlled-by "Deployment" "d2")
                                  :annotations {:deployment.kubernetes.io/revision "1"}}
    :spec {:replicas 1} :status {:replicas 2}}
   {:kind "Pod" :metadata {:name "web-1-old" :deletionTimestamp deleted-at :ownerReferences (controlled-by "ReplicaSet" "r2")}
    :status {:conditions ready-conditions}}
   {:kind "Pod" :metadata {:name "web-1-new" :ownerReferences (controlled-by "ReplicaSet" "r2")} :status {}}
   {:kind "Deployment" :metadata {:name "shop" :uid "d3" :generation 1 :annotations {:deployment.kubernetes.io/revision "2"}}
    :spec {:replicas 1} :status {:observedGeneration 1}}
   {:kind "ReplicaSet" :metadata {:name "shop-1" :uid "r3" :ownerReferences (controlled-by "Deployment" "d3")
                                  :annotations {:deployment.kubernetes.io/revision "1"}}
    :spec {:replicas 0} :status {:replicas 1}}
   {:kind "ReplicaSet" :metadata {:name "shop-2" :uid "r4" :ownerReferences (controlled-by "Deployment" "d3")
                                  :annotations {:deployment.kubernetes.io/revision "2"}}
    :spec {:replicas 1} :status {:replicas 1}}
   {:kind "Pod" :metadata {:name "shop-1-a" :ownerReferences (controlled-by "ReplicaSet" "r3")} :status (crash-looping exec-format-error)}
   {:kind "Pod" :metadata {:name "shop-2-a" :ownerReferences (controlled-by "ReplicaSet" "r4")} :status {:conditions ready-conditions}}
   {:kind "Pod" :metadata {:name "unowned"} :status {:containerStatuses [{:state {:waiting {:reason "ErrImagePull"}}}]}}
   {:kind "Pod" :metadata {:name "once"} :status {:phase "Succeeded"}}
   {:kind "Pod" :metadata {:name "debug"} :status {:conditions ready-conditions}}
   {:kind "Pod" :metadata {:name "leaving" :deletionTimestamp deleted-at} :status {:conditions ready-conditions}}
   {:kind "Pod" :metadata {:name "halted"}
    :status {:containerStatuses [{:name "app" :state {:terminated {:reason "Error" :exitCode 1}}
                                  :lastState {:terminated {:reason "Error" :exitCode 255 :message exec-format-error}}}]}}
   {:kind "Pod" :metadata {:name "workload-ns-uid-1" :ownerReferences [{:apiVersion "v1" :kind "Namespace" :name "mf-env-a" :uid uid}]}
    :status {:containerStatuses [{:name "workload" :state {:running {}}}
                                 {:name "cache" :state {:terminated {:reason "Error" :exitCode 1}}}]}}
   {:kind "StatefulSet" :metadata {:name "db" :uid "s1" :generation 3}
    :spec {} :status {:observedGeneration 2 :replicas 1 :updateRevision "db-2"}}
   {:kind "Pod" :metadata {:name "db-0" :labels {:controller-revision-hash "db-2"} :ownerReferences (controlled-by "StatefulSet" "s1")}
    :status {:conditions ready-conditions}}
   {:kind "StatefulSet" :metadata {:name "cache" :uid "s2" :generation 1}
    :spec {:replicas 3} :status {:observedGeneration 1 :replicas 2 :updateRevision "cache-2"}}
   {:kind "Pod" :metadata {:name "cache-0" :labels {:controller-revision-hash "cache-2"}
                           :ownerReferences (controlled-by "StatefulSet" "s2")}
    :status {:conditions ready-conditions}}
   {:kind "Pod" :metadata {:name "cache-1" :labels {:controller-revision-hash "cache-1"}
                           :ownerReferences (controlled-by "StatefulSet" "s2")}
    :status {:conditions ready-conditions}}
   {:kind "Pod" :metadata {:name "adopted" :labels {:controller-revision-hash "cache-2"}
                           :ownerReferences [{:kind "StatefulSet" :uid "s2"}]}
    :status {:conditions ready-conditions}}
   {:kind "DaemonSet" :metadata {:name "agent" :uid "a1" :generation 3 :annotations {:deprecated.daemonset.template.generation "2"}}
    :status {:observedGeneration 3 :desiredNumberScheduled 3 :currentNumberScheduled 2 :numberReady 2
             :updatedNumberScheduled 2}}
   {:kind "Pod" :metadata {:name "agent-old" :labels {:pod-template-generation "1"} :ownerReferences (controlled-by "DaemonSet" "a1")}
    :status {:conditions ready-conditions}}
   {:kind "Pod" :metadata {:name "agent-new" :labels {:pod-template-generation "2"} :ownerReferences (controlled-by "DaemonSet" "a1")}
    :status {}}
   {:kind "Pod" :metadata {:name "agent-b" :labels {:pod-template-generation "2"} :ownerReferences (controlled-by "DaemonSet" "a1")}
    :status {:conditions ready-conditions}}
   {:kind "DaemonSet" :metadata {:name "fresh" :uid "a3" :generation 1 :annotations {:deprecated.daemonset.template.generation "1"}}
    :status {:currentNumberScheduled 0 :desiredNumberScheduled 0 :numberMisscheduled 0 :numberReady 0}}
   {:kind "DaemonSet" :metadata {:name "edge" :uid "a2" :generation 2 :annotations {:deprecated.daemonset.template.generation "2"}}
    :status {:observedGeneration 2 :desiredNumberScheduled 1 :currentNumberScheduled 1 :numberReady 1}}
   {:kind "Pod" :metadata {:name "edge-old" :labels {:pod-template-generation "1"} :ownerReferences (controlled-by "DaemonSet" "a2")}
    :status {:conditions ready-conditions}}
   {:kind "Job" :metadata {:name "migrate" :uid "j1"} :status {:conditions [{:type "Failed" :status "True"}]}}
   {:kind "Job" :metadata {:name "seed" :uid "j2"} :status {}}
   {:kind "Pod" :metadata {:name "migrate-a" :ownerReferences (controlled-by "Job" "j1")} :status (crash-looping exec-format-error)}
   {:kind "Job" :metadata {:name "load" :uid "j3"} :status {:conditions [{:type "Complete" :status "True"}]}}
   {:kind "Pod" :metadata {:name "load-a" :ownerReferences (controlled-by "Job" "j3")} :status (crash-looping exec-format-error)}
   {:kind "Pod" :metadata {:name "load-b" :ownerReferences (controlled-by "Job" "j3")} :status {:phase "Succeeded"}}
   {:kind "Job" :metadata {:name "steady" :uid "j4"} :spec {:parallelism 1} :status {:active 1}}
   {:kind "Pod" :metadata {:name "steady-a" :ownerReferences (controlled-by "Job" "j4")} :status (crash-looping exec-format-error)}
   {:kind "Job" :metadata {:name "batch" :uid "j5"} :spec {:parallelism 2 :completions 3} :status {:active 1 :succeeded 2}}
   {:kind "Job" :metadata {:name "paused" :uid "j6"} :spec {:suspend true}
    :status {:conditions [{:type "Suspended" :status "True"}]}}
   {:kind "Job" :metadata {:name "intake" :uid "j7"} :spec {:parallelism 2} :status {:active 1}}
   {:kind "Job" :metadata {:name "drain" :uid "j8"} :spec {:parallelism 2} :status {:active 1 :succeeded 1}}
   {:kind "Job" :metadata {:name "tally" :uid "j9"} :spec {:parallelism 2}
    :status {:active 1 :succeeded 0 :uncountedTerminatedPods {:succeeded ["tally-a-uid"]}}}
   {:kind "Service" :metadata {:name "api"} :spec {:ports [{:port 80} {:port 9090}]}}
   {:kind "Service" :metadata {:name "outside"} :spec {:type "ExternalName" :ports [{:port 80}]}}
   {:kind "Service" :metadata {:name "bare"} :spec {:clusterIP "None"}}
   {:kind "EndpointSlice" :metadata {:labels {:kubernetes.io/service-name "api"}}
    :endpoints [{:addresses ["192.0.2.1"] :conditions {:ready true}}
                {:addresses ["192.0.2.2"] :conditions {:ready false}}
                {:addresses ["192.0.2.3"]}]}
   {:kind "EndpointSlice" :metadata {:labels {:kubernetes.io/service-name "other"}} :endpoints [{:addresses ["192.0.2.9"]}]}
   (failed-create "a1" admission-refusal)
   (failed-create "a1" admission-refusal)
   (failed-create "j2" quota-refusal)
   (failed-create "s2" replica-refusal)
   (failed-create "a2" surge-refusal)
   (failed-create "j7" intake-refusal)
   (failed-create "j8" drain-refusal)
   (failed-create "j9" uncounted-refusal)
   (failed-create "r1" "stale: the ReplicaSet has every pod it wants")
   (failed-create "j1" "stale: the Job has finished")
   (failed-create "j4" "stale: the Job runs the one pod it wants")
   (failed-create "j5" "stale: the Job runs a pod for each completion left")
   (failed-create "j6" "stale: the Job is suspended")
   (failed-create "gone" "stale: the controller was deleted")
   {:kind "Event" :reason "BackOff" :involvedObject {:uid "a1"} :message "not a refusal"}])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} target
  "A handle's target: its UID names the fixture cluster and namespace."
  (target-with (handle/environment-uid cluster-uid uid)))

(def ^{:stratum 2} placed
  "The fixture target as its namespace sees it, as manifests and file calls take it."
  (target-with uid))

(defn ^{:stratum 2} unlabelled-read
  "A namespace read showing `ns-uid` with no isolation label or profile hash."
  [ns-uid]
  (result 0 (listing cluster-uid (namespace-metadata ns-uid nil nil))))

(defn ^{:stratum 2} profiled-read
  "A namespace read showing `ns-uid` made for the dedicated kernel under `profile`."
  [ns-uid profile]
  (result 0 (listing cluster-uid (namespace-metadata ns-uid "dedicated-kernel" profile))))

(defn ^{:stratum 2} namespace-read
  "A namespace read showing `ns-uid` as the provider makes it for the fixture request now."
  [ns-uid]
  (result 0 (listing cluster-uid (namespace-metadata ns-uid "dedicated-kernel" (handle/profile-hash (settings) :isolation/dedicated-kernel)))))

(defn ^{:stratum 2} labelled-read
  "A namespace read showing `ns-uid` made for `isolation` under the profile
   the fixture settings give it, with no profile hash when they map none."
  [ns-uid isolation]
  (result 0 (listing cluster-uid (namespace-metadata ns-uid isolation (handle/profile-hash (settings) (keyword "isolation" isolation))))))

(defn ^{:stratum 2} provider-runner
  "A provider's `(runner settings args stdin)` over `scripted`."
  [calls answers]
  (let [run (scripted calls answers)]
    (fn [_settings args stdin] (run args stdin))))

(defn ^{:stratum 2} enforcing-runner
  "`provider-runner`, with each server-side dry run that `answers` leave
   open refused by the policy the enforcement check expects to refuse it,
   as kubectl prints such a refusal on kind: a pod labelled as a readiness
   check by the check-pod policy, any other by kind. Its pod policy reads the last
   parameter applied through it, `applied-digest` before one, or, given
   `frozen`, that digest whatever is applied, as a stale API server does."
  ([calls answers] (enforcing-runner calls answers nil))
  ([calls answers frozen]
   (let [run (scripted calls (conj (vec answers) [["create" "-f" "-" "--dry-run=server"] ::refused]))
         read-digest (atom (or frozen applied-digest))
         requests (enforcement/requests "ns" {} {})
         by-kind (into {} (map (juxt (comp :kind :probe/manifest) identity)) requests)
         room-pod (first (filter :probe/installer? requests))
         check-pod (first (filter #(get-in % [:probe/manifest :metadata :labels manifests/check-label]) requests))]
     (fn [_settings args stdin]
       (let [answer (run args stdin)
             sent #(json/parse-string stdin true)]
         (when (and (= ["apply" "-f" "-"] args) (not frozen))
           (reset! read-digest (get-in (sent) [:data :digest])))
         (cond
           (not= ::refused answer) answer
           (get-in (sent) [:metadata :labels (keyword enforcement/parameter-label)]) (probe-refusal @read-digest)
           :else (let [labelled? (get-in (sent) [:metadata :labels (keyword manifests/check-label)])
                       {:probe/keys [policy message]} (cond
                                                        labelled? check-pod
                                                        (get-in (sent) [:spec :automountServiceAccountToken]) room-pod
                                                        :else (by-kind (:kind (sent))))]
                   (failed-with (str "The x \"y\" is invalid: : ValidatingAdmissionPolicy '" policy "' with binding '" policy
                                     "' denied request: " message)))))))))
