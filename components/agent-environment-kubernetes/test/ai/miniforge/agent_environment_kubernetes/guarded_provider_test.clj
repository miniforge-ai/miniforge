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
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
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
      (update :metadata assoc :uid (str (random-uuid)) :namespace fx/namespace-name :name fx/pod)))

(defn- ^{:stratum 0} reply [pod]
  (fx/result 0 (json/generate-string pod)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} observe! [directory response]
  (let [cluster (random-uuid)
        trusted? (atom true)
        settings (fx/settings)
        profile (handle/profile-hash settings :isolation/dedicated-kernel)
        listed (fx/listing (str cluster) (fx/namespace-metadata fx/uid "dedicated-kernel" profile))
        run (fn [_ args _]
              (case (vec (take 2 args))
                ["config" "view"] (fx/result 0 (if (some #{"--raw"} args) transport fx/server))
                ["get" "namespace"] (do (reset! trusted? (not= :withdraw response)) (fx/result 0 listed))
                ["get" "pod"] (do (is (some #{"--ignore-not-found=true"} args)) response)))
        provider (kube/guard-acquisition (kube/create-provider settings run) cluster (constantly false)
                                         directory (hash/content-hash transport) (fn [_ _] @trusted?))]
    (protocol/observe provider (fx/target-with (handle/environment-uid (str cluster) fx/uid)))))

(deftest ^{:stratum 1} recovery-installation
  (let [dir (Files/createTempDirectory "pinned-" (make-array FileAttribute 0))
        root (.toPath (.getCanonicalFile (.toFile dir)))
        cluster (random-uuid)
        digest (hash/content-hash transport)
        input (atom transport)
        calls (atom [])
        run (fn [settings args _]
              (is (true? (:kubernetes/disable-kuberc? settings)))
              (swap! calls conj args)
              (if (some #{"--flatten"} args)
                (fx/result 0 @input)
                (do (is (= transport (slurp (:kubernetes/kubeconfig settings))))
                    (fx/result 0 fx/server))))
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
         (is (= [:anomalies.agent-environment-kubernetes/cluster-mismatch] (protocol/probe guarded fx/request)))))
     #(Files/delete dir))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} incomplete-pod-reads
  (let [dir (Files/createTempDirectory "pod-" (make-array FileAttribute 0))
        observe (partial observe! (.toPath (.getCanonicalFile (.toFile dir))))
        pod (answer "True")]
    (cleanup/finish!
     (fn []
       (testing "given loss of endpoint trust after namespace lookup → no readiness conclusion"
         (is (= :anomalies.agent-environment-kubernetes/kubectl-unavailable (anomaly/subtype (observe :withdraw)))))
       (testing "given a failed or mismatched read → recovery remains pending"
         (doseq [response [fx/unreachable fx/not-found (fx/result 0 "{") (reply {}) (reply (assoc pod :kind "List"))
                           (reply (assoc-in pod [:metadata :namespace] "other"))
                           (reply (assoc-in pod [:metadata :name] "other"))
                           (reply (update pod :metadata dissoc :uid))]]
           (is (anomaly/anomaly? (observe response)))))
       (testing "given confirmed absence or a real readiness result → report that state"
         (is (false? (:observed/ready? (observe (fx/result 0 "")))))
         (is (false? (:observed/ready? (observe (reply (answer "False"))))))
         (is (true? (:observed/ready? (observe (reply pod)))))))
     #(Files/delete dir))))

(comment (recovery-installation))
