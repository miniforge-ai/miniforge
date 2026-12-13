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
  (:require [clojure.java.shell]
   [ai.miniforge.agent-environment-kubernetes.cluster-target :as target]
   [ai.miniforge.agent-environment-kubernetes.interface :as kube]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} cluster (or (target/kind-target) (target/native-target)))

(def ^{:stratum 0} check-files
  "Test presence and namespace without reading the bearer token into a result."
  "cd /var/run/secrets/kubernetes.io/serviceaccount && test -s token && test -s ca.crt && test \"$(cat namespace)\" = \"$1\"")

(defn- ^{:stratum 0} request []
  {:environment/isolation :isolation/shared-kernel :environment/namespace-key? true
   :environment/tenant-id (random-uuid) :environment/run-id (random-uuid) :environment/task-id (random-uuid)
   :environment/limits {:limits/cpu-millicores 100 :limits/memory-mib 64 :limits/ephemeral-storage-mib 64}})

(defn- ^{:stratum 0} as-provider [admin settings args stdin]
  (admin settings (into ["--as=system:serviceaccount:miniforge-agent-environment:provider"] args) stdin))

(defn- ^{:stratum 0} read-api [run args]
  (let [reply (run (into ["get" "-n" "default" "-o" "json"] args) nil)]
    (when (zero? (:kubectl/exit reply)) (json/parse-string (:kubectl/out reply) true))))

(defn- ^{:stratum 0} may-deploy? [run space answer]
  (let [account (str "--as=system:serviceaccount:" space ":miniforge-room")
        result (run [account "-n" space "auth" "can-i" "create" "deployments.apps"] nil)]
    (= answer (str/trim (:kubectl/out result)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} addresses [run]
  (let [service (:spec (read-api run ["service" "kubernetes"]))
        slices (:items (read-api run ["endpointslices" "-l" "kubernetes.io/service-name=kubernetes"]))]
    (into [{:ip (:clusterIP service) :port (:port (first (:ports service)))}]
          (for [{:keys [addressType endpoints ports]} slices :when (= "IPv4" addressType)
                endpoint endpoints ip (:addresses endpoint) port ports]
            {:ip ip :port (:port port)}))))

(defn- ^{:stratum 1} check-binding [admin settings space]
  (let [binding {:apiVersion "rbac.authorization.k8s.io/v1" :kind "RoleBinding"
                 :metadata {:name (str "room-key-" (random-uuid)) :namespace space}
                 :roleRef {:apiGroup "rbac.authorization.k8s.io" :kind "ClusterRole"
                           :name "miniforge-agent-environment-room"}
                 :subjects [{:kind "ServiceAccount" :name "miniforge-room" :namespace space}]}
        submit (fn [manifest] (as-provider admin settings ["create" "-f" "-" "--dry-run=server"]
                                           (json/generate-string manifest)))]
    (testing "given another subject, namespace or binding name → refused by provider admission"
      (doseq [object [(assoc-in binding [:subjects 0 :name] "default")
                      (assoc-in binding [:subjects 0 :namespace] "default")
                      (assoc-in binding [:metadata :name] "another-binding")]]
        (let [result (submit object)]
          (is (= 1 (:kubectl/exit result)))
          (is (str/includes? (:kubectl/err result) "miniforge-agent-environment-provider-rolebindings")))))))

(defn- in-pod [provider run leased expected]
  (let [space (:target/namespace leased)
        path "/tmp/kubectl"
        pod (str "workload-" (last (str/split (:target/uid leased) #"/")))
        command (fn [args] (protocol/exec! provider leased {:exec/argv args :exec/timeout-ms 20000}))]
    (when (= expected "yes")
      (let [binary (str/trim (:out (clojure.java.shell/sh "which" "kubectl")))
            copy (run ["-n" space "cp" binary (str pod ":" path)] nil)]
        (is (= 0 (:kubectl/exit copy)))
        (is (= 0 (:exec/exit (command ["chmod" "700" path]))))))
    (println "In-pod metadata" (:exec/stdout (command ["sh" "-c" "cd /var/run/secrets/kubernetes.io/serviceaccount && test -r token && test -r ca.crt && echo readable $KUBERNETES_SERVICE_HOST $KUBERNETES_SERVICE_PORT"])))
    (println "In-pod targets" (:kubernetes/room-api (:settings provider)))
    (when (= "yes" expected)
      (let [root "/var/run/secrets/kubernetes.io/serviceaccount/"
            config {:kind "Config" :apiVersion "v1" :current-context "room"
                    :clusters [{:name "local" :cluster {:server "https://kubernetes.default.svc" :certificate-authority (str root "ca.crt")}}]
                    :contexts [{:name "room" :context {:cluster "local" :user "room" :namespace space}}]
                    :users [{:name "room" :user {:tokenFile (str root "token")}}]}]
        (is (= 0 (:exec/exit (command ["sh" "-c" "echo \"$1\" >/tmp/local" "sh" (json/generate-string config)]))))))
    (doseq [[namespace answer] [[space expected] ["default" "no"]]]
      (let [result (command [path "--kubeconfig=/tmp/local" "--cache-dir=/tmp/cache" "--request-timeout=12s" "auth" "can-i" "create" "deployments.apps" "-n" namespace])]
        (println "In-pod permission" (= namespace space) "expected" answer "exit" (:exec/exit result) "destination" (re-find #"(?:localhost|[0-9.]+):[0-9]+" (str (:exec/stderr result))) "error" (re-find #"(?i)context deadline exceeded|i/o timeout|timed out|connection refused|no such host|certificate|unauthorized|forbidden|not found|permission denied" (str (:exec/stderr result))) "reply" (str/trim (str (:exec/stdout result))))
        (is (= answer (str/trim (str (:exec/stdout result)))))))))
(defn- ^{:stratum 1} verify-key [provider run leased]
  (let [space (:target/namespace leased)
        command {:exec/argv ["sh" "-c" check-files "sh" space] :exec/timeout-ms 10000}]
    (testing "given a live key → projected files and local deployment authority"
      (is (= 0 (:exec/exit (protocol/exec! provider leased command))))
      (is (may-deploy? run space "yes")))
    (in-pod provider run leased "yes") (testing "given a stale handle → no withdrawal"
      (is (not= :outcome/applied (protocol/revoke-key! provider (update leased :target/uid str "-old"))))
      (is (may-deploy? run space "yes")))
    (testing "given two withdrawals → idempotent and no more deployment authority"
      (dotimes [_ 2] (is (= :outcome/applied (protocol/revoke-key! provider leased))))
      (in-pod provider run leased "no") (is (may-deploy? run space "no")))))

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
              (check-binding admin settings (:target/namespace leased))
              (verify-key provider run leased))
            (finally
              (is (= :outcome/applied (:step/outcome (peek (:deprovision/steps (protocol/deprovision! provider leased)))))))))))))

(comment
  (request)
  :rcf)
