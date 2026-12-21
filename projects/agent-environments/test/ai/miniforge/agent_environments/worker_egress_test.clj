;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environments.worker-egress-test
  "Through the real lease controller and governed native worker, replacing only kubectl."
  (:require [ai.miniforge.agent-environment-kubernetes.interface :as kube]
            [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.agent-worker.interface :as worker]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} settings
  (assoc (kube/default-settings)
         :kubernetes/context "fixture"
         :kubernetes/runtimes {:isolation/dedicated-kernel {:runtime/class "isolated" :runtime/node-selector {}}}
         :kubernetes/worker-egress {:gateway [{:ip "192.0.2.1" :port 443}] :dns [{:ip "192.0.2.53" :port 53}]}))

(defn- ^{:stratum 0} reply [value]
  {:kubectl/exit 0 :kubectl/out (if (string? value) value (json/generate-string value)) :kubectl/err ""})

(defn- ^{:stratum 0} request [acting run task expiry]
  (let [digest (apply str (repeat 64 "a"))]
    {:environment/contract-version env/contract-version
     :environment/tenant-id (:acting/tenant-id acting)
     :environment/principal-id (:acting/principal-id acting)
     :environment/run-id run
     :environment/task-id task
     :environment/placement-id digest
     :environment/template-hash digest
     :environment/policy-hash digest
     :environment/isolation :isolation/dedicated-kernel
     :environment/expires-at expiry
     :environment/limits {:limits/cpu-millicores 500 :limits/memory-mib 512 :limits/ephemeral-storage-mib 1024}}))

(defn- ^{:stratum 0} issue [now acting effect scope expiry]
  (grant/issue {:principal (str (:acting/principal-id acting))
                :effect-class effect
                :scope scope
                :constraints {:constraint/max-count 1}
                :expires-at expiry} now))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} kubectl [objects effects scenario]
  (fn [_ [op resource path :as args] stdin]
    (let [{:strs [Namespace Pod NetworkPolicy]} @objects]
      (case op
        "config" (reply "https://fixture.invalid")
        "create" (let [object (assoc-in (json/parse-string stdin true) [:metadata :uid] (str (random-uuid)))]
                   (swap! objects assoc (:kind object) object)
                   (reply object))
        "get" (case resource
                "namespace" (reply {:items (cond-> [{:metadata {:name "kube-system" :uid "cluster"}}] Namespace (conj Namespace))})
                "pod" (reply (assoc Pod :status {:conditions [{:type "Ready" :status "True"}]
                                                :containerStatuses [{:name "workload" :ready true}]}))
                "--raw" (if (= "/readyz" path)
                          (reply "ok")
                          (reply {:apiVersion "networking.k8s.io/v1" :kind "NetworkPolicyList"
                                  :metadata {:resourceVersion "432"} :items (if NetworkPolicy [NetworkPolicy] [])}))
                (reply "found"))
        "exec" (let [launch? (str/includes? (last args) "; then p=$(")]
                 (swap! effects conj (if launch? :launch :exec))
                 (cond
                   (and launch? (= scenario :retry)) {:kubectl/exit 1 :kubectl/out "" :kubectl/err "connection dropped"}
                   launch? (reply "4242:123:42:00000000000000000000000000000001\n")
                   (some #(str/includes? % "exec cat") args)
                   {:kubectl/exit 1 :kubectl/out "" :kubectl/err "command terminated with exit code 1\n"}
                   :else (reply "")))
        (reply "")))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-governed-launch-rechecks-the-acquired-placement
  (doseq [scenario [:before-start :during-launch :retry :healthy]]
    (let [now (Instant/now) expiry (.plusSeconds now 300)
          tenant (random-uuid) run (random-uuid) task (random-uuid)
          acting {:acting/tenant-id tenant :acting/principal-id (random-uuid) :acting/established-at (str now)}
          req (request acting run task expiry)
          provision (issue now acting :effect/provision (select-keys req [:environment/tenant-id :environment/run-id :environment/task-id]) expiry)
          spend (issue now acting :effect/spend {:worker/tenant-id tenant :worker/run-id run :worker/task-id task} expiry)
          objects (atom {}) effects (atom [])
          provider (kube/create-provider settings (kubectl objects effects scenario))
          environment (env/create-controller {:provider provider :clock (constantly now) :ledger (env/memory-ledger)
                                              :emit! (constantly nil) :persist! (constantly nil) :current-grant (constantly provision)})
          lease (:environment/lease (env/acquire! environment acting provision req))
          config {:config/worker :worker/codex :config/workdir "/work" :config/model "fixture-model"}
          binding (worker/bind acting lease spend config 1)
          supply! (fn []
                    (swap! effects conj :credential)
                    (when (= :during-launch scenario) (swap! objects dissoc "NetworkPolicy"))
                    (apply str (repeat 43 "f")))
          native (worker/governed-codex-worker "https://fixture.invalid/v1" supply!)
          wc (worker/create-controller {:workers {:worker/codex native} :environment environment :clock (constantly now)})
          submission {:submission/binding binding :submission/config config :submission/prompt "fixture"}]
      (is (some? lease))
      (is (true? (:readiness/ready? (env/readiness environment acting lease))))
      (when (= :before-start scenario) (swap! objects dissoc "NetworkPolicy"))
      (let [started (worker/start! wc acting spend lease submission)]
        (case scenario
          :before-start (do (is (= :anomalies.agent-worker/environment-not-ready (anomaly/subtype started)))
                            (is (empty? @effects)))
          :during-launch (do (is (anomaly/anomaly? started))
                             (is (= [:credential] (remove #{:exec} @effects))))
          :retry (do (is (true? (get-in started [:anomaly/data :call/may-still-run?])))
                     (swap! objects dissoc "NetworkPolicy")
                     (reset! effects [])
                     (is (= :anomalies.agent-worker/environment-not-ready
                            (anomaly/subtype (worker/start! wc acting spend lease submission))))
                     (is (empty? @effects)))
          :healthy (do (is (= binding (:session/binding started)))
                       (is (= [:credential :launch] (remove #{:exec} @effects)))))))))
