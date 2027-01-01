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
(ns ai.miniforge.sandbox.orders-runtime-integration-test
  (:require
   [ai.miniforge.agent-environment.interface.protocol :as provider]
   [ai.miniforge.agent-environment-kubernetes.interface :as kube]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-data.interface :as data]
   [ai.miniforge.sandbox-http.orders-installation :as installation]
   [ai.miniforge.sandbox-http.orders-runtime :as runtime]
   [ai.miniforge.sandbox.orders-fixtures :as fixtures]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is]])
  (:import (java.nio.file Files LinkOption) (java.nio.file.attribute FileAttribute)
           (java.time Instant) (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} review [scope time]
  (let [settings (assoc (kube/default-settings) :kubernetes/context "test"
                        :kubernetes/kubectl "/private/bin/kubectl" :kubernetes/kubeconfig "/private/config")
        input {:limits {:bytes 4096 :depth 12 :lifetime-seconds 3600}
               :text (slurp (io/resource "config/sandbox-definition/orders.edn"))
               :image (str "localhost:5000/sbx/orders@sha256:" (apply str (repeat 64 "a")))
               :target {:capabilities (provider/capabilities (kube/create-provider settings))
                        :policy-revision 1 :verified-isolation #{:isolation/shared-kernel}
                        :egress :none :service-graph? true :preview? false :access :private}}
        basis {:operation-id (:operation scope) :correlation (random-uuid)
               :scope {:environment/tenant-id (:tenant scope) :environment/task-id (:environment scope)
                       :environment/run-id (:run scope)}
               :request {:key "one" :plan-ref "orders" :version "1.0" :plan-digest (:digest (data/local-orders input))}}]
    {:input input :settings settings
     :approval {:admission basis :principal (random-uuid) :target (:target scope) :policy :allow
                :admitted-at time :expires-at (.plusSeconds time 60)
                :policy-revision 1 :policy-hash (apply str (repeat 64 "b"))}}))

(defn- ^{:stratum 0} recover! [config original root prepared]
  (let [basis (get-in original [:approval :admission])
        cluster (random-uuid)
        directory (Files/createTempDirectory root "transport" (make-array FileAttribute 0))
        transport (json/generate-string {:contexts [{:name "test" :context {:cluster "one" :user "local"}}]
                                         :clusters [{:name "one" :cluster {:server "https://one.invalid" :certificate-authority-data "QQ=="}}]
                                         :users [{:name "local" :user {:token "fixture"}}]})
        digest (hash/content-hash transport)
        opts (assoc (dissoc config :approved! :clock) :cluster cluster :transport-hash digest :transport-directory directory
                    :exclusive-endpoint? (fn [uid pin] (and (= uid cluster) (= pin digest))))
        calls (atom [])
        system {:kind "Namespace" :apiVersion "v1" :metadata {:name "kube-system" :uid (str cluster)}}
        run (fn [_ [op resource :as args] _]
              (swap! calls conj [op resource])
              {:kubectl/exit 0 :kubectl/err ""
               :kubectl/out (case [op resource]
                              ["config" "view"] (if (some #{"--flatten"} args) transport "https://one.invalid")
                              ["get" "namespace"] (json/generate-string {:apiVersion "v1" :kind "List" :items [system]})
                              (throw (AssertionError. "unexpected effect")))})
        build kube/create-provider
        prior (kube/guard-acquisition (build (:settings prepared) run) cluster (constantly true) directory digest (:exclusive-endpoint? opts))
        pin (provider/recovery-binding prior)
        review (dissoc original :approval)
        restore runtime/recovery-provider!]
    (with-redefs [kube/create-provider #(build % run)]
      (let [rebuild #(restore % basis review pin)
            fresh (rebuild opts)
            target {:target/namespace "orders" :target/generation 1}]
        (is (= pin (provider/recovery-binding fresh)))
        (is (= (:settings prepared) (:settings fresh)))
        (is (= {:observed/uid nil :observed/generation nil :observed/ready? false} (provider/observe fresh target)))
        (with-redefs-fn {#'runtime/flat? (fn [_] (throw (RuntimeException. (java.io.IOException. "read"))))}
          #(is (nil? (rebuild opts))))
        (is (= provider/not-submitted @(provider/start-provision! fresh target {:environment/isolation :isolation/shared-kernel})))
        (is (not-any? #(= "create" (first %)) @calls))
        (doseq [bad [(assoc opts :credentials directory) (assoc opts :transport-directory (:credentials config))
                     (dissoc opts :transport-hash) (assoc opts :transport-hash (hash/content-hash "other"))
                     (assoc opts :exclusive-endpoint? (constantly false)) (assoc opts :target (random-uuid))
                     (assoc opts :tenant (random-uuid)) (assoc opts :cluster (random-uuid)) (dissoc opts :installation)]]
          (is (nil? (rebuild bad))))
        (is (nil? (restore opts basis review (apply str (repeat 64 "b")))))
        (is (nil? (restore opts (assoc-in basis [:request :plan-digest] "changed") review pin)))
        (is (nil? (restore opts basis (assoc-in review [:settings :kubernetes/services] []) pin)))
        (is (nil? (restore opts basis (assoc-in review [:settings :kubernetes/image] "other") pin)))
        (let [child (Files/createTempDirectory directory "nested" (make-array FileAttribute 0))]
          (is (nil? (rebuild opts)))
          (Files/delete child))
        (.unlock (:fence opts))
        (try (is (nil? (rebuild opts))) (finally (.lock (:fence opts))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exercise! [root fence]
  (let [scope (fixtures/scope)
        now (Instant/parse "2026-12-01T00:00:00Z")
        live (atom (review scope now))
        clock (atom now)
        credentials (Files/createTempDirectory root "orders" (make-array FileAttribute 0))
        db (ledger/file-ledger (str (.resolve root "ledger")))
        installation {:ledger db :expected (store/store-identity! db true) :custody (signing/memory-custody)}
        basis (get-in @live [:approval :admission])
        config {:tenant (:tenant scope) :target (:target scope) :principal (get-in @live [:approval :principal])
                :installation installation :credentials credentials :clock #(deref clock) :fence fence
                :approved! #(when (= basis %) @live)}
        prepare #(runtime/prepare! % basis)
        original @live]
    (is (nil? (prepare config)))
    (let [pin (installation/enroll! installation credentials scope)
          {:keys [provider resolve!]} (prepare config)
          services (get-in provider [:settings :kubernetes/services])]
      (let [reads (atom 0)
            once (fn [_] (when (= 1 (swap! reads inc)) original))]
        (is (nil? (prepare (assoc config :approved! once))))
        (is (= 2 @reads)))
      (is (= ["db" "api"] (mapv :service/name services)))
      (is (= (repeat 2 {"PROBE_DIGEST" (:verifier pin)}) (map :service/env services)))
      (is (= (:target scope) (:target (resolve! basis))))
      (is (nil? (resolve! (assoc basis :operation-id (random-uuid)))))
      (.unlock fence)
      (try
        (is (nil? (prepare config)))
        (is (nil? (resolve! basis)))
        (finally (.lock fence)))
      (doseq [field [:principal :tenant :target]]
        (is (nil? (prepare (assoc config field (random-uuid))))))
      (doseq [[path value] [[[:settings :kubernetes/context] ""]
                            [[:settings :kubernetes/kubectl] "kubectl"]
                            [[:settings :kubernetes/kubeconfig] nil]
                            [[:settings :kubernetes/services] []]
                            [[:settings :kubernetes/room-api] []]
                            [[:settings :kubernetes/worker-egress] {}]
                            [[:input :target :capabilities :capabilities/max-limits :limits/memory-mib] 9999]
                            [[:input :target :verified-isolation] #{}]
                            [[:input :text] "broken"] [[:approval :policy] :deny]]]
        (reset! live (assoc-in original path value))
        (is (nil? (prepare config)))
        (is (nil? (resolve! basis))))
      (doseq [value [nil (assoc-in original [:settings :kubernetes/context] "other")
                     (assoc-in original [:approval :policy-hash] (apply str (repeat 64 "a")))]]
        (reset! live value)
        (is (nil? (resolve! basis))))
      (reset! live original)
      (reset! clock (.plusSeconds now 60))
      (is (nil? (resolve! basis)))
      (recover! config original root provider)
      (reset! clock now)
      (is (= :allow (:policy (resolve! basis))))
      (Files/delete (.resolve credentials (str (:environment scope) ".orders")))
      (is (nil? (resolve! basis)))
      (is (nil? (prepare config))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} revalidate-every-handoff
  (let [root (.toRealPath (Files/createTempDirectory "runtime-" (make-array FileAttribute 0)) (make-array LinkOption 0))
        fence (ReentrantLock.)]
    (.lock fence)
    (try
      (exercise! root fence)
      (finally
        (.unlock fence)
        (doseq [file (reverse (file-seq (.toFile root)))] (Files/delete (.toPath file)))))))

(comment (revalidate-every-handoff))
