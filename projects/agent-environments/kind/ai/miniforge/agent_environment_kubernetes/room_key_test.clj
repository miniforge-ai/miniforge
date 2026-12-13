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
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} cluster (or (target/kind-target) (target/native-target)))

(def ^{:stratum 0} check-files
  "Test presence and namespace without reading the bearer token into a result."
  "cd /var/run/secrets/kubernetes.io/serviceaccount && test -r token && test -s token && test -s ca.crt && test -s \"$KUBECONFIG\" && test \"$(cat namespace)\" = \"$1\"")

(defn- ^{:stratum 0} request []
  {:environment/isolation :isolation/shared-kernel :environment/namespace-key? true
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

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stage-client [provider run leased]
  (let [space (:target/namespace leased)
        pod (manifests/pod-name (last (str/split (:target/uid leased) #"/")))
        binary (linux-client)]
    (when (is (some? binary) "Supply a Linux kubectl for the workload architecture via MINIFORGE_ROOM_TEST_KUBECTL")
      (is (= 0 (:kubectl/exit (run ["-n" space "cp" binary (str pod ":" client)] nil))))
      (is (= 0 (:exec/exit (in-room provider leased ["chmod" "700" client])))))))

(defn- ^{:stratum 1} check-access [provider leased namespace allowed?]
  (let [args [client "--cache-dir=/tmp/cache" "--request-timeout=12s" "auth" "can-i" "create" "deployments.apps"]
        result (in-room provider leased (cond-> args namespace (conj "-n" namespace)))]
    (is (= (if allowed? 0 1) (:exec/exit result)))
    (is (= (if allowed? "yes" "no") (str/trim (str (:exec/stdout result)))))))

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
        delayed (manifests/pod-manifest settings runtime (assoc leased :target/uid stale) (request))
        binding {:apiVersion "rbac.authorization.k8s.io/v1" :kind "RoleBinding"
                 :metadata {:name (str "room-key-" uid) :namespace space}
                 :roleRef {:apiGroup "rbac.authorization.k8s.io" :kind "ClusterRole"
                           :name "miniforge-agent-environment-room"}
                 :subjects [{:kind "ServiceAccount" :name "miniforge-room" :namespace space}]}
        submit (fn [manifest] (as-provider admin settings ["create" "-f" "-" "--dry-run=server"]
                                           (json/generate-string manifest)))]
    (testing "given delayed creates from a prior room → neither workload nor binding can use this room"
      (doseq [[_ object] (butlast (room/resources settings (assoc leased :target/uid stale)))]
        (is (str/includes? (:kubectl/err (submit object)) "bootstrap and revoke only its keyed room")))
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

(defn- ^{:stratum 1} verify-key [provider leased]
  (let [space (:target/namespace leased)
        command {:exec/argv ["sh" "-c" check-files "sh" space] :exec/timeout-ms 10000}]
    (testing "given a live key → projected files and local deployment authority"
      (is (= 0 (:exec/exit (protocol/exec! provider leased command))))
      (check-access provider leased nil true)
      (check-access provider leased "default" false))
    (testing "given a stale handle → no withdrawal"
      (is (not= :outcome/applied (protocol/revoke-key! provider (update leased :target/uid str "-old"))))
      (check-access provider leased space true))
    (testing "given two withdrawals → idempotent and no more deployment authority"
      (dotimes [_ 2] (is (= :outcome/applied (protocol/revoke-key! provider leased))))
      (check-access provider leased nil false))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-provider-issues-and-withdraws-only-the-leased-key
  (when (is (some? cluster))
    (let [admin (partial target/pinned-run kube/kubectl-run cluster)
          run (partial admin (:cluster/settings cluster))
          settings (assoc (:cluster/settings cluster) :kubernetes/room-api (addresses run))
          provider (kube/create-provider settings (fn [s args input] (let [r (as-provider admin s args input)] (when (and (not= 0 (:kubectl/exit r)) (contains? #{"create" "delete" "get"} (first args))) (println :failed (first args) (subs (str (:kubectl/err r)) 0 (min 850 (count (str (:kubectl/err r))))))) r)))
          target {:target/namespace (str "mf-env-key-" (random-uuid)) :target/generation 1}
          installed (kube/install-access! settings admin)] (when (:install/failure installed) (println :install (peek (:install/steps installed)) (take-last 1 [(subs (str (get-in installed [:install/failure :kubectl/err])) 0 (min 1800 (count (str (get-in installed [:install/failure :kubectl/err])))))]) (keys (:install/failure installed))))
      (when (is (= :outcome/applied (:step/outcome (peek (:install/steps installed)))))
        (is (true? (:capabilities/namespace-key? (protocol/capabilities provider))))
        (let [provisioned (protocol/provision! provider target (request))
              leased (assoc target :target/uid (:provision/uid provisioned))]
          (try+
            (when (is (= [:step/pod-ready :outcome/applied]
                         ((juxt :step/name :step/outcome) (peek (:provision/steps provisioned)))))
              (allow-api run settings (:target/namespace leased))
              (stage-client provider run leased)
              (verify-key provider leased)
              (check-binding admin settings leased))
            (finally
              (is (= :outcome/applied (:step/outcome (peek (:deprovision/steps (protocol/deprovision! provider leased)))))))))))))

(comment
  (request)
  :rcf)
