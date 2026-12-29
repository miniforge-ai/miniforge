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
(ns ai.miniforge.agent-environment-kubernetes.room-key-test
  "Issue and withdraw a key as the confined provider on a disposable cluster."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster-target :as target]
   [ai.miniforge.agent-environment-kubernetes.interface :as kube]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.room :as room]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.time Duration Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} cluster (or (target/kind-target) (target/native-target)))

(def ^{:stratum 0} check-files
  "Test presence and namespace without reading the bearer token into a result."
  "cd /var/run/secrets/kubernetes.io/serviceaccount && test -r token && test -s token && test -s ca.crt && test -s \"$KUBECONFIG\" && test \"$(cat namespace)\" = \"$1\"")

(def ^{:stratum 0} token-lifetime
  "Print only the token's lifetime, its exp claim less its iat claim, never the token."
  (str "p=$(cut -d. -f2 /var/run/secrets/kubernetes.io/serviceaccount/token | tr '_-' '/+'); "
       "while [ $(( ${#p} % 4 )) -ne 0 ]; do p=\"$p=\"; done; c=$(echo \"$p\" | base64 -d); "
       "echo $(( $(echo \"$c\" | sed 's/.*\"exp\":\\([0-9]*\\).*/\\1/') - $(echo \"$c\" | sed 's/.*\"iat\":\\([0-9]*\\).*/\\1/') ))"))

(defn- ^{:stratum 0} request [lease-seconds]
  {:environment/isolation :isolation/shared-kernel :environment/namespace-key? true
   :environment/expires-at (.plusSeconds (Instant/now) lease-seconds)
   :environment/tenant-id (random-uuid) :environment/run-id (random-uuid) :environment/task-id (random-uuid)
   :environment/limits {:limits/cpu-millicores 500 :limits/memory-mib 256 :limits/ephemeral-storage-mib 256}})

(defn- ^{:stratum 0} as-provider [admin settings args stdin]
  (admin settings (into ["--as=system:serviceaccount:miniforge-agent-environment:provider"] args) stdin))

(defn- ^{:stratum 0} read-api [run args]
  (let [reply (run (into ["get" "-n" "default" "-o" "json"] args) nil)]
    (when (zero? (:kubectl/exit reply)) (json/parse-string (:kubectl/out reply) true))))

(def ^{:stratum 0} client "/tmp/kubectl")

(defn- ^{:stratum 0} linux-client
  "Copy only an executable Linux binary. Never copy a credential wrapper or a config."
  []
  (let [configured (System/getenv "MINIFORGE_ROOM_TEST_KUBECTL")
        paths (str/split (System/getenv "PATH") (re-pattern java.io.File/pathSeparator))
        file (if configured (io/file configured) (some #(let [f (io/file % "kubectl")] (when (.canExecute f) f)) paths))]
    (when (and file (.isFile file) (.canExecute file))
      (with-open [input (io/input-stream file)]
        (when (= [127 69 76 70] (vec (.readNBytes input 4))) (.getCanonicalPath file))))))

(defn- ^{:stratum 0} in-room [provider leased argv]
  (protocol/exec! provider leased {:exec/argv argv :exec/timeout-ms 20000}))

(defn- ^{:stratum 0} allow-api [run settings space]
  (let [crd (run ["get" "crd" "ciliumnetworkpolicies.cilium.io" "--ignore-not-found" "-o" "name"] nil)
        ports (mapv (fn [n] {:port (str n) :protocol "TCP"}) (distinct (map :port (rest (:kubernetes/room-api settings)))))
        policy {:apiVersion "cilium.io/v2" :kind "CiliumNetworkPolicy"
                :metadata {:namespace space :name "key-api"}
                :spec {:endpointSelector {:matchLabels {room/label "true"}}
                       :egress [{:toEntities ["kube-apiserver"] :toPorts [{:ports ports}]}]}}]
    (when (seq (:kubectl/out crd))
      (is (seq ports))
      (when (seq ports)
        (is (= 0 (:kubectl/exit (run ["create" "-f" "-"] (json/generate-string policy)))))))))

(def ^{:stratum 0} stubborn-workload
  "PID 1 ignores SIGTERM; the marker lets the test verify the handler is installed."
  ["sh" "-c" "trap '' TERM; touch /tmp/term-ignored; while :; do sleep 1; done"])

(defn- ^{:stratum 0} read-workload [admin settings space pod]
  (let [answer (admin settings ["get" "pod" pod "-n" space "-o" "json"] nil)]
    (when (zero? (:kubectl/exit answer)) (json/parse-string (:kubectl/out answer) true))))

(defn- ^{:stratum 0} await-eviction [read-pod]
  (let [poll-ms 2000
        max-attempts 60]
    (loop [n 0]
      (let [pod (read-pod)
            exited? (and (= "DeadlineExceeded" (get-in pod [:status :reason]))
                         (get-in pod [:status :containerStatuses 0 :state :terminated :finishedAt]))]
        (if (or exited? (= n max-attempts)) pod
            (do (Thread/sleep poll-ms) (recur (inc n))))))))

(defn- ^{:stratum 0} check-exit-time [pod]
  (let [;; Allow reconciliation and minimum shutdown delay, but not 30 seconds of grace.
        deadline-tolerance-seconds 15
        sigkill-exit-code 137
        started (get-in pod [:status :startTime])
        deadline (get-in pod [:spec :activeDeadlineSeconds])
        terminated (get-in pod [:status :containerStatuses 0 :state :terminated])
        finished (:finishedAt terminated)]
    (is (= "Failed" (get-in pod [:status :phase])))
    (is (= "DeadlineExceeded" (get-in pod [:status :reason])))
    (is (= sigkill-exit-code (:exitCode terminated)))
    (when (and (is (string? started)) (is (pos-int? deadline)) (is (string? finished)))
      (let [due (.plusSeconds (Instant/parse started) deadline)
            delay (.getSeconds (Duration/between due (Instant/parse finished)))]
        (is (<= 0 delay deadline-tolerance-seconds) (str "Container exit relative to deadline: " delay " seconds"))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stage-client [provider run leased]
  (let [space (:target/namespace leased)
        pod (manifests/pod-name (last (str/split (:target/uid leased) #"/")))
        binary (linux-client)]
    (when (is (some? binary) "Supply a Linux kubectl for the workload architecture via MINIFORGE_ROOM_TEST_KUBECTL")
      (is (= 0 (:kubectl/exit (run ["-n" space "cp" binary (str pod ":" client)] nil))))
      (is (= 0 (:exec/exit (in-room provider leased ["chmod" "700" client])))))))

(defn- ^{:stratum 1} addresses [run]
  (let [service (:spec (read-api run ["service" "kubernetes"]))
        slices (:items (read-api run ["endpointslices" "-l" "kubernetes.io/service-name=kubernetes"]))]
    (into [{:ip (:clusterIP service) :port (:port (first (:ports service)))}]
          (for [{:keys [addressType endpoints ports]} slices :when (= "IPv4" addressType)
                endpoint endpoints ip (:addresses endpoint) port ports]
            {:ip ip :port (:port port)}))))

(defn- ^{:stratum 1} check-binding [admin settings leased]
  (let [space (:target/namespace leased)
        uid (last (str/split (:target/uid leased) #"/"))
        stale (str (random-uuid))
        runtime (get-in settings [:kubernetes/runtimes :isolation/shared-kernel])
        delayed (manifests/pod-manifest settings runtime (assoc leased :target/uid stale) (request 3600) (Instant/now))
        binding {:apiVersion "rbac.authorization.k8s.io/v1" :kind "RoleBinding"
                 :metadata {:name (str "room-key-" uid) :namespace space}
                 :roleRef {:apiGroup "rbac.authorization.k8s.io" :kind "ClusterRole"
                           :name "miniforge-agent-environment-room"}
                 :subjects [{:kind "ServiceAccount" :name "miniforge-room" :namespace space}]}
        submit (fn [manifest] (as-provider admin settings ["create" "-f" "-" "--dry-run=server"]
                                           (json/generate-string manifest)))]
    (testing "given delayed creates from a prior room → neither workload nor binding can use this room"
      (doseq [[_ object] (butlast (room/resources settings (assoc leased :target/uid stale)))]
        (is (str/includes? (:kubectl/err (submit object)) "bootstrap only worker egress or its keyed room")))
      (is (str/includes? (:kubectl/err (submit delayed)) "miniforge-agent-environment-provider-pods"))
      (let [old (assoc-in binding [:metadata :name] (str "room-key-" stale))]
        (is (str/includes? (:kubectl/err (submit old)) "miniforge-agent-environment-provider-rolebindings"))))
    (testing "given another subject, namespace or binding name → refused by provider admission"
      (doseq [object [(assoc-in binding [:subjects 0 :name] "default")
                      (assoc-in binding [:subjects 0 :namespace] "default")
                      (assoc-in binding [:metadata :name] "another-binding")]]
        (let [result (submit object)]
          (is (= 1 (:kubectl/exit result)))
          (is (str/includes? (:kubectl/err result) "miniforge-agent-environment-provider-rolebindings")))))))

(defn- ^{:stratum 1} check-deadline
  "The live workload stops by its lease's end and each token lasts 600
   seconds. Its own shape, resent, passes admission and meets only the
   existing pod, as it does with the longest lease's deadline; without a
   deadline, past the longest lease or with an hour token, provider
   admission refuses it."
  [admin settings provider leased]
  (let [space (:target/namespace leased)
        uid (last (str/split (:target/uid leased) #"/"))
        runtime (get-in settings [:kubernetes/runtimes :isolation/shared-kernel])
        longest (get-in settings [:kubernetes/room-limits :room/max-lease-seconds])
        live (manifests/pod-manifest settings runtime (assoc leased :target/uid uid) (request 3600) (Instant/now))
        submit #(:kubectl/err (as-provider admin settings ["create" "-f" "-" "--dry-run=server"] (json/generate-string %)))
        set-deadline (admin settings ["get" "pod" (manifests/pod-name uid) "-n" space "-o" "jsonpath={.spec.activeDeadlineSeconds}"] nil)
        lifetime (protocol/exec! provider leased {:exec/argv ["sh" "-c" token-lifetime] :exec/timeout-ms 10000})]
    (testing "given a keyed workload → a deadline within the lease and a 600-second token"
      (is (<= 1 (or (parse-long (str/trim (str (:kubectl/out set-deadline)))) 0) 3600))
      (is (= "600" (str/trim (str (:exec/stdout lifetime))))))
    (testing "given its own shape again, or a deadline of exactly the longest lease → past admission, refused only as a duplicate"
      (is (str/includes? (submit live) "already exists"))
      (is (str/includes? (submit (assoc-in live [:spec :activeDeadlineSeconds] longest)) "already exists")))
    (testing "given no deadline, too long a deadline or token, or nonzero grace → refused by admission"
      (doseq [pod [(update live :spec dissoc :activeDeadlineSeconds)
                   (assoc-in live [:spec :activeDeadlineSeconds] (inc longest))
                   (update live :spec dissoc :terminationGracePeriodSeconds)
                   (assoc-in live [:spec :terminationGracePeriodSeconds] 1)
                   (update-in live [:spec :volumes] (fn [vs] (mapv #(cond-> % (:projected %)
                                                                            (assoc-in [:projected :sources 0 :serviceAccountToken :expirationSeconds] 3600))
                                                                   vs)))]]
        (is (str/includes? (submit pod) "miniforge-agent-environment-provider-pods"))))))

(defn- ^{:stratum 1} verify-key [provider leased]
  (let [space (:target/namespace leased)
        command {:exec/argv ["sh" "-c" check-files "sh" space] :exec/timeout-ms 10000}
        check-access (fn [namespace allowed?]
                       (let [args [client "--cache-dir=/tmp/cache" "--request-timeout=12s" "auth" "can-i" "create" "deployments.apps"]
                             result (in-room provider leased (cond-> args namespace (conj "-n" namespace)))]
                         (is (= (if allowed? 0 1) (:exec/exit result)))
                         (is (= (if allowed? "yes" "no") (str/trim (str (:exec/stdout result)))))))]
    (testing "given a live key → projected files and local deployment authority"
      (is (= 0 (:exec/exit (protocol/exec! provider leased command))))
      (check-access nil true)
      (check-access "default" false))
    (testing "given a stale handle → no withdrawal"
      (is (not= :outcome/applied (protocol/revoke-key! provider (update leased :target/uid str "-old"))))
      (check-access space true))
    (testing "given two withdrawals → idempotent and no more deployment authority"
      (dotimes [_ 2] (is (= :outcome/applied (protocol/revoke-key! provider leased))))
      (check-access nil false))))

(defn- ^{:stratum 1} check-eviction
  "The kubelet kills a SIGTERM-resistant keyed workload near its active deadline."
  [admin settings]
  (let [settings (assoc settings :kubernetes/keep-alive stubborn-workload)
        provider (kube/create-provider settings (partial as-provider admin))
        target {:target/namespace (str "mf-env-key-" (random-uuid)) :target/generation 1}
        lease-seconds 40
        provisioned (protocol/provision! provider target (request lease-seconds))
        leased (assoc target :target/uid (:provision/uid provisioned))
        pod (manifests/pod-name (last (str/split (str (:target/uid leased)) #"/")))
        read-pod (partial read-workload admin settings (:target/namespace target) pod)
        signal ["sh" "-c" "while [ ! -f /tmp/term-ignored ]; do sleep 1; done; kill -TERM 1 && sleep 1 && kill -0 1"]]
    (try+
      (when (is (= :outcome/applied (:step/outcome (peek (:provision/steps provisioned)))))
        (is (= 0 (:exec/exit (in-room provider leased signal))))
        (check-exit-time (await-eviction read-pod)))
      (finally
        (protocol/deprovision! provider leased)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-provider-issues-and-withdraws-only-the-leased-key
  (when (is (some? cluster))
    (let [admin (partial target/pinned-run kube/kubectl-run cluster)
          run (partial admin (:cluster/settings cluster))
          settings (assoc (:cluster/settings cluster) :kubernetes/room-api (addresses run))
          provider (kube/create-provider settings (partial as-provider admin))
          target {:target/namespace (str "mf-env-key-" (random-uuid)) :target/generation 1}
          installed (kube/install-access! settings admin)]
      (when (is (= :outcome/applied (:step/outcome (peek (:install/steps installed)))))
        (is (true? (:capabilities/namespace-key? (protocol/capabilities provider))))
        (let [provisioned (protocol/provision! provider target (request 3600))
              leased (assoc target :target/uid (:provision/uid provisioned))]
          (try+
            (when (is (= [:step/pod-ready :outcome/applied]
                         ((juxt :step/name :step/outcome) (peek (:provision/steps provisioned)))))
              (allow-api run settings (:target/namespace leased))
              (stage-client provider run leased)
              (check-deadline admin settings provider leased)
              (verify-key provider leased)
              (check-binding admin settings leased))
            (finally
              (is (= :outcome/applied (:step/outcome (peek (:deprovision/steps (protocol/deprovision! provider leased))))))))
          (check-eviction admin settings))))))

(comment
  (request 3600)
  :rcf)
