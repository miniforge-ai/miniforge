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
(ns ai.miniforge.agent-environment-kubernetes.guarded-provider-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.access :as access]
   [ai.miniforge.agent-environment-kubernetes.boundary.staging :as staging]
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.interface :as kube]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is testing]])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} transport
  (json/generate-string
   {:contexts [{:name "kind-test" :context {:cluster "one" :user "operator"}}]
    :users [{:name "operator" :user {:token "fixture"}}]
    :clusters [{:name "one" :cluster {:server fx/server :certificate-authority-data "QQ=="}}]}))

(defn- ^{:stratum 0} answer [ready]
  (-> (json/parse-string (fx/pod-json "dedicated-kernel" fx/kata ready) true)
      (assoc :kind "Pod" :apiVersion "v1")
      (assoc-in [:spec :containers] [{:name "workload"}])
      (update :metadata assoc :uid (str (random-uuid)) :namespace fx/namespace-name :name fx/pod)))

(defn- ^{:stratum 0} reply [pod]
  (fx/result 0 (json/generate-string pod)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} observe! [directory response]
  (let [cluster (random-uuid)
        trusted? (atom true)
        settings (fx/settings)
        profile (handle/profile-hash settings :isolation/dedicated-kernel)
        uid (str (random-uuid))
        meta (fx/namespace-metadata uid "dedicated-kernel" profile)
        bound? (atom false)
        listed (fx/listing (str cluster) (case response
                                           :no-uid (dissoc meta :uid)
                                           :invalid-uid (assoc meta :uid " ")
                                           (:wrong-list :wrong-item :missing) nil
                                           meta))
        listed (case response
                 :wrong-list (json/generate-string (assoc (json/parse-string listed true) :kind "PodList"))
                 :wrong-item (json/generate-string (assoc-in (json/parse-string listed true) [:items 0 :kind] "Pod"))
                 listed)
        run (fn [_ args _]
              (case (vec (take 2 args))
                ["config" "view"] (fx/result 0 (if (some #{"--raw"} args) transport fx/server))
                ["get" "namespace"] (do (reset! trusted? (not= :withdraw response)) (fx/result 0 listed))
                ["get" "pod"] (do (is (some #{"--ignore-not-found=true"} args))
                                  (cond
                                    (= response :before-binding) (if @bound? (fx/result 0 "") (fx/failed-with "(Forbidden)"))
                                    (fn? response) (reply (response (manifests/pod-name uid)))
                                    :else response))))
        provider (kube/guard-acquisition (kube/create-provider settings run) cluster (constantly false)
                                         directory (hash/content-hash transport) (fn [_ _] @trusted?))
        observe #(protocol/observe provider (fx/target-with (when-not (= response :before-binding) (handle/environment-uid (str cluster) uid))))]
    (when (= response :before-binding)
      (is (anomaly/anomaly? (observe)))
      (let [installer (fn [[cmd _ namespace] body]
                        (case cmd
                          "get" (reply {:items [{:metadata meta}]})
                          "apply" (do (is (= fx/namespace-name namespace))
                                      (reset! bound? (= (json/generate-string (manifests/pod-access-binding namespace {"app.kubernetes.io/managed-by" manifests/managed-by})) body))
                                      (fx/result 0 ""))))]
        (is (nil? (access/backfill-failure installer)))))
    (observe)))

(deftest ^{:stratum 1} recovery-installation
  (let [dir (Files/createTempDirectory "pinned-" (make-array FileAttribute 0))
        root (.toPath (.getCanonicalFile (.toFile dir)))
        cluster (random-uuid)
        digest (hash/content-hash transport)
        input (atom transport)
        observed (atom cluster)
        calls (atom [])
        run (fn [settings args _]
              (is (true? (:kubernetes/disable-kuberc? settings)))
              (swap! calls conj args)
              (if (some #{"--flatten"} args)
                (fx/result 0 @input)
                (do (is (= transport (slurp (:kubernetes/kubeconfig settings))))
                    (case (vec (take 2 args))
                      ["get" "namespace"] (reply {:metadata {:name "kube-system" :uid (str @observed)}})
                      ["get" "nodes"] (fx/result 0 "node/one")
                      ["get" "runtimeclass"] (fx/result 0 "runtimeclass/kata")
                      ["get" "--raw"] (fx/result 0 "ok")
                      ["config" "view"] (fx/result 0 fx/server)))))
        initial (kube/create-provider (fx/settings) run)
        bind (fn [provider expected trust!]
               (kube/guard-acquisition provider cluster (constantly false) root expected trust!))
        current? (fn [id approved] (and (= id cluster) (= approved digest)))]
    (cleanup/finish!
     (fn []
       (testing "given no endpoint assurance → no config read"
         (is (nil? (bind initial digest (constantly false))))
         (is (empty? @calls)))
       (testing "given a different transport or external token file → no provider"
         (is (nil? (bind initial (hash/content-hash "other") (constantly true))))
         (let [different (json/generate-string (assoc-in (json/parse-string transport true) [:users 0 :user :tokenFile] "external"))]
           (reset! input different)
           (is (nil? (bind initial (hash/content-hash different) (constantly true))))))
       (reset! input transport)
       (let [guarded (bind initial digest current?)
             binding-of protocol/recovery-binding
             restored (bind initial digest current?)]
         (is (nil? (bind guarded digest current?)))
         (is (= :recovery/unbound (binding-of initial)))
         (is (string? (binding-of guarded)))
         (is (= (binding-of guarded) (binding-of restored)))
         (is (not= (binding-of guarded) (binding-of (assoc-in restored [:settings :kubernetes/services] fx/services))))
         (reset! input "changed")
         (is (= [] (protocol/probe guarded fx/request)))
         (reset! observed (random-uuid))
         (is (= [:anomalies.agent-environment-kubernetes/cluster-mismatch] (protocol/probe guarded fx/request)))))
     #(Files/delete dir))))

(deftest ^{:stratum 1} guarded-submission
  (doseq [scenario [:withdraw :distrust :timeout :wrong :generation :uid :pod-uid :unreadable]]
    (let [dir (Files/createTempDirectory "submit-" (make-array FileAttribute 0))
          root (.toPath (.getCanonicalFile (.toFile dir)))
          cluster (random-uuid)
          identified? (atom false)
          revoked (atom nil)
          creates (atom [])
          run (fn [_ args stdin]
                (case (vec (take 2 args))
                  ["config" "view"] (fx/result 0 (if (some #{"--flatten"} args) transport fx/server))
                  ["get" "namespace"] (do (reset! identified? true) (fx/result 0 (fx/listing (str cluster) nil)))
                  ["create" "-f"] (let [manifest (json/parse-string stdin true)]
                                    (swap! creates conj (:kind manifest))
                                    (if (= scenario :timeout)
                                      (anomaly/anomaly :timeout "No reply" {})
                                      (reply (cond-> (assoc-in manifest [:metadata :uid] (str (random-uuid)))
                                               (= scenario :wrong) (assoc :kind "Pod")
                                               (= scenario :generation) (assoc-in [:metadata :labels :miniforge.ai/lease-generation] "99")
                                               (= scenario :uid) (assoc-in [:metadata :uid] "invalid")
                                               (and (= scenario :pod-uid) (= "Pod" (:kind manifest))) (update :metadata dissoc :uid)))))
                  ["wait" "--for=condition=Ready"] (fx/result 0 "")
                  ["get" "pod"] (do (is (= scenario :unreadable)) fx/unreachable)))
          provider (kube/guard-acquisition (kube/create-provider (fx/settings) run) cluster
                                           #(not= :withdraw @revoked) root (hash/content-hash transport)
                                           (fn [_ _] (not= :distrust @revoked)))
          stage! staging/invoke!
          intercept! (fn [directory body invoke!]
                       (stage! directory body (fn [file]
                                                (when @identified? (reset! revoked scenario))
                                                (invoke! file))))]
      (cleanup/finish!
       (fn []
         (with-redefs [staging/invoke! intercept!]
           (let [pending (protocol/start-provision! provider (fx/target-with nil) fx/request)]
             (is (= scenario @revoked))
             (if (#{:withdraw :distrust} scenario)
               (do (is (empty? @creates))
                   (is (realized? pending))
                   (is (= protocol/not-submitted @pending)))
               (do (is (= (if (#{:pod-uid :unreadable} scenario) ["Namespace" "RoleBinding" "Pod"] ["Namespace"]) @creates))
                   (is (not= protocol/not-submitted @pending))
                   (is (true? (:provision/reconcile? @pending)))
                   (is (= :outcome/uncertain (:step/outcome (last (:provision/steps @pending))))))))))
       #(Files/delete dir)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} incomplete-pod-reads
  (let [dir (Files/createTempDirectory "pod-" (make-array FileAttribute 0))
        observe (partial observe! (.toPath (.getCanonicalFile (.toFile dir))))
        pod (answer "True")
        named (fn [p] #(assoc-in p [:metadata :name] %))]
    (cleanup/finish!
     (fn []
       (testing "given loss of endpoint trust after namespace lookup → no readiness conclusion"
         (is (= :anomalies.agent-environment-kubernetes/kubectl-unavailable (anomaly/subtype (observe :withdraw)))))
       (testing "given a failed or mismatched read → recovery remains pending"
         (doseq [response [:wrong-list :wrong-item :no-uid :invalid-uid fx/unreachable fx/not-found (fx/result 0 "{") (reply {}) (named (assoc pod :kind "List"))
                           (named (assoc pod :spec {}))
                           (fx/result nil "") (named (assoc pod :status {})) (named (assoc pod :status {:phase "Running"}))
                           (named (answer "Unknown"))
                           (named (update pod :status dissoc :containerStatuses))
                           (named (assoc-in pod [:status :conditions] [{:type "Ready"}]))
                           (named (assoc-in pod [:status :containerStatuses] [{:name "workload"}]))
                           (named (assoc-in pod [:metadata :namespace] "other"))
                           (reply (assoc-in pod [:metadata :name] "other"))
                           (named (update pod :metadata dissoc :uid))]]
           (is (anomaly/anomaly? (observe response)))))
       (testing "given a crash before pod access → require independent installer backfill before retry"
         (let [result (observe :before-binding)]
           (is (string? (:observed/uid result)))
           (is (false? (:observed/ready? result)))))
       (testing "given confirmed absence or a real readiness result → report that state"
         (is (contains? (observe :missing) :observed/uid))
         (is (nil? (:observed/uid (observe :missing))))
         (is (false? (:observed/ready? (observe (named (assoc pod :status {:phase "Pending"}))))))
         (is (false? (:observed/ready? (observe (fx/result 0 "")))))
         (is (false? (:observed/ready? (observe (named (answer "False"))))))
         (is (true? (:observed/ready? (observe (named pod)))))))
     #(Files/delete dir))))

(comment (recovery-installation))
