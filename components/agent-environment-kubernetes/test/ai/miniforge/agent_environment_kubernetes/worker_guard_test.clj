;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environment-kubernetes.worker-guard-test
  (:require [ai.miniforge.agent-environment-kubernetes.provider :as provider]
            [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
            [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
            [ai.miniforge.agent-environment.interface.protocol :as protocol]
            [ai.miniforge.anomaly.interface :as anomaly]
            [cheshire.core :as json]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} placement (apply str (repeat 64 "a")))

(def ^{:stratum 0} settings
  (assoc (fx/settings) :kubernetes/worker-egress
         {:gateway [{:ip "192.0.2.1" :port 443}] :dns [{:ip "192.0.2.53" :port 53}]}))

(defn- ^{:stratum 0} runner [objects calls change]
  (fn [_ [op resource :as args] stdin]
    (let [manifest (when (= "create" op) (json/parse-string stdin true))
          kind (:kind manifest)
          created (assoc-in manifest [:metadata :uid] (if (= kind "Namespace") fx/uid kind))
          answer #(fx/result 0 (json/generate-string %))]
      (swap! calls conj (or kind args))
      (case [op resource]
        ["config" "view"] (fx/result 0 fx/server)
        ["create" "-f"] (do (swap! objects assoc kind created) (answer created))
        ["get" "namespace"] (fx/result 0 (fx/listing fx/cluster-uid (get-in @objects ["Namespace" :metadata])))
        ["get" "pod"] (answer (assoc (get @objects "Pod") :status
                                     {:conditions fx/ready-conditions :containerStatuses [{:name "workload" :ready true}]}))
        ["get" "--raw"] (answer {:kind "NetworkPolicyList" :apiVersion "networking.k8s.io/v1"
                                 :metadata {:resourceVersion "32"} :items (@change [(get @objects "NetworkPolicy")])})
        (fx/result 0 "")))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} provision [config alter]
  (let [objects (atom {}) calls (atom []) change (atom alter)
        provider (kubernetes/create-provider config (runner objects calls change))
        result (protocol/provision! provider (assoc fx/target :target/uid nil) (assoc fx/request :environment/placement-id placement))]
    {:objects objects :calls calls :change change :provider provider :result result}))

(deftest ^{:stratum 1} guarded-policy-installation
  (doseq [failure [:list :namespace :mismatch :partial :foreign]]
    (let [cluster (str (random-uuid)) uid (str (random-uuid))
          objects (atom {})
          original (runner objects (atom []) (atom (if (= failure :mismatch) (constantly []) identity)))
          run (fn [config [cmd resource :as args] stdin]
                (let [answer (original config args stdin)]
                  (cond
                    (and (= "get" cmd) (get @objects "NetworkPolicy")
                         (= resource (case failure :list "--raw" :namespace "namespace" nil))) fx/unreachable
                    (and (= "create" cmd) (get @objects "NetworkPolicy") (= failure :partial)) (fx/result 0 "{}")
                    (and (= "create" cmd) (get @objects "NetworkPolicy") (= failure :foreign))
                    (update answer :kubectl/out #(.replace % fx/namespace-name "another"))
                    :else (update answer :kubectl/out #(-> % (.replace fx/cluster-uid cluster) (.replace fx/uid uid))))))
          provider (assoc (kubernetes/create-provider settings run) ::provider/acquisition {:cluster cluster :allowed? (constantly true)})
          result (protocol/provision! provider (fx/target-with nil) (assoc fx/request :environment/placement-id placement))]
      (is (contains? @objects "NetworkPolicy"))
      (is (not (contains? @objects "Pod")))
      (is (= (not= failure :mismatch) (true? (:provision/reconcile? result))))
      (is (= (if (= failure :mismatch) :outcome/failed :outcome/uncertain)
             (:step/outcome (last (:provision/steps result))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-no-pod-before-verification
  (doseq [[config alter] [[(fx/settings) identity] [settings (constantly [])] [settings #(conj % {:spec {:egress [{}]}})]]]
    (let [{:keys [objects result]} (provision config alter)]
      (is (nil? (get @objects "Pod")))
      (is (= :outcome/failed (:step/outcome (last (:provision/steps result))))))))

(deftest ^{:stratum 2} test-live-worker-policy
  (let [{:keys [calls objects provider result change]} (provision settings identity)
        target (assoc fx/target :target/placement-id placement :target/workload-uid (:provision/workload-uid result))
        ready? #(:observed/ready? (protocol/observe provider %))
        exec! #(protocol/exec! provider target {:exec/argv ["true"] :exec/timeout-ms 1000})]
    (is (= ["Namespace" "RoleBinding" "NetworkPolicy" "Pod"] (filter string? @calls)))
    (is (every? #(= :outcome/applied (:step/outcome %)) (:provision/steps result)))
    (is (true? (ready? target)))
    (is (= 0 (:exec/exit (exec!))))
    (is (false? (ready? (update target :target/generation inc))))
    (is (false? (ready? (dissoc target :target/workload-uid))))
    (reset! change (constantly []))
    (reset! calls [])
    (is (false? (ready? target)))
    (is (anomaly/anomaly? (exec!)))
    (is (not-any? #(= "exec" (first %)) @calls))
    (reset! change #(assoc-in % [0 :metadata :uid] "replacement"))
    (is (false? (ready? target)))
    (reset! change identity)
    (swap! objects assoc-in ["Pod" :spec :hostNetwork] true)
    (is (false? (ready? target)))
    (swap! objects update-in ["Pod" :spec] dissoc :hostNetwork)
    (swap! objects assoc-in ["Pod" :metadata :uid] "replacement")
    (is (false? (ready? target)))))

(deftest ^{:stratum 2} guarded-placement-observation
  (let [{:keys [provider result change objects]} (provision settings identity)
        cluster (str (random-uuid))
        uid (str (random-uuid))
        target (assoc fx/target :target/uid (str cluster "/" uid) :target/placement-id placement
                      :target/workload-uid (:provision/workload-uid result))
        seen (fn [failure]
               (let [reads (atom 0)
                     run (fn [config [cmd resource :as args] stdin]
                           (let [reply ((:runner provider) config args stdin)]
                             (if (and (= cmd "get")
                                      (or (and (= resource "--raw") (= :policy failure))
                                          (and (= resource "namespace") (= 2 (swap! reads inc)) (= :namespace failure))))
                               fx/unreachable
                               (update reply :kubectl/out #(-> % (.replace fx/cluster-uid cluster) (.replace fx/uid uid))))))]
                 (protocol/observe (assoc provider ::provider/acquisition {:cluster cluster} :runner run) target)))]
    (let [binding-of #(protocol/recovery-binding (assoc provider ::provider/acquisition {:cluster cluster} :settings %))]
      (is (not= (binding-of settings) (binding-of (assoc-in settings [:kubernetes/worker-egress :gateway 0 :port] 8443)))))
    (is (true? (:observed/ready? (seen nil))))
    (is (anomaly/anomaly? (seen :policy)))
    (is (anomaly/anomaly? (seen :namespace)))
    (reset! change #(assoc-in % [0 :metadata :namespace] "another"))
    (is (anomaly/anomaly? (seen nil)))
    (reset! change (constantly [{}]))
    (is (anomaly/anomaly? (seen nil)))
    (reset! change (constantly []))
    (is (false? (:observed/ready? (seen nil))))
    (swap! objects assoc-in ["Pod" :metadata :uid] "different")
    (is (anomaly/anomaly? (seen nil)))))
