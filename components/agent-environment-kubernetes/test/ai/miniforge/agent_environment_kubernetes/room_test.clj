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
(ns ai.miniforge.agent-environment-kubernetes.room-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.interface :as kube]
   [ai.miniforge.agent-environment-kubernetes.room :as room]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} api [{:ip "192.0.2.1" :port 6443}])

(def ^{:stratum 0} keyed
  (assoc fx/request :environment/isolation :isolation/shared-kernel :environment/namespace-key? true
         :environment/expires-at (.plusSeconds (Instant/now) 3600)))

(defn- ^{:stratum 0} attempt
  "The objects a provision sends and its last step; with `clock`, the
   provider reads the time from it."
  [settings request refuse & [clock]]
  (let [objects (atom [])
        answers [[["config"] (fx/result 0 fx/server)] [["get" "namespace"] (fx/namespace-read fx/uid)]]
        run (fx/provider-runner (atom []) answers)
        runner (fn [opts args input]
                 (if (= "create" (first args))
                   (let [seen (swap! objects conj (json/parse-string input true))]
                     (if (= refuse (count seen)) fx/unsent (fx/created fx/uid)))
                   (run opts args input)))
        provider (cond-> (kube/create-provider settings runner) clock (assoc :clock clock))
        result (protocol/provision! provider (fx/target-with nil) request)]
    {:objects @objects :last-step (peek (:provision/steps result))}))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} offered (assoc (fx/settings) :kubernetes/room-api api))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-operator-must-offer-a-safe-room
  (testing "given a CIDR, malformed IP or invalid port → refuse the settings"
    (doseq [entry [{:ip "0.0.0.0/0" :port 443} {:ip "256.0.0.1" :port 443}
                   {:ip "192.0.2.1" :port 0} {:ip "192.0.2.1" :port 65536}]]
      (is (some? (kube/settings-failure (assoc offered :kubernetes/room-api [entry]))))))
  (testing "given no endpoints, sidecars or special placement → no key capability or provision"
    (doseq [settings [(fx/settings) (assoc offered :kubernetes/services fx/services)
                      (assoc-in offered [:kubernetes/runtimes :isolation/shared-kernel :runtime/node-selector] fx/kata-nodes)]]
      (is (not (:capabilities/namespace-key? (protocol/capabilities (kube/create-provider settings)))))
      (is (empty? (:objects (attempt settings keyed nil))))))
  (is (empty? (:objects (attempt offered (assoc fx/request :environment/namespace-key? true) nil)))))

(deftest ^{:stratum 2} test-the-operator-controls-counts-and-container-defaults
  (testing "given missing, non-positive or oversized defaults → invalid keyed settings"
    (doseq [settings [(dissoc offered :kubernetes/room-limits)
                      (assoc-in offered [:kubernetes/room-limits :room/counts :pods] 0)
                      (assoc-in offered [:kubernetes/max-limits :limits/cpu-millicores] 499)
                      (assoc-in offered [:kubernetes/max-limits :limits/ephemeral-storage-mib] 255)]]
      (is (some? (kube/settings-failure settings)))))
  (testing "given operator limits → enforce them and mark every setup write with the UID"
    (let [settings (-> offered
                       (assoc-in [:kubernetes/room-limits :room/counts :pods] 17)
                       (assoc-in [:kubernetes/room-limits :limits/cpu-millicores] 250))
          objects (:objects (attempt settings keyed nil))]
      (is (= "17" (get-in objects [2 :spec :hard :count/pods])))
      (is (= "250m" (get-in objects [5 :spec :limits 0 :default :cpu])))
      (doseq [object (subvec objects 2 8)]
        (is (= fx/uid (get-in object [:metadata :labels :miniforge.ai/room-uid])))))))

(deftest ^{:stratum 2} test-the-workload-follows-the-room-controls
  (testing "given an ordinary request → neither label nor key nor projected volume"
    (let [objects (:objects (attempt offered (assoc keyed :environment/namespace-key? false) nil))]
      (is (= ["Namespace" "RoleBinding" "Pod"] (mapv :kind objects)))
      (is (nil? (get-in (first objects) [:metadata :labels (keyword room/label)])))
      (is (not-any? :projected (get-in (peek objects) [:spec :volumes])))
      (is (not (contains? (:spec (peek objects)) :activeDeadlineSeconds)))
      (is (not (contains? (:spec (peek objects)) :terminationGracePeriodSeconds)))))
  (testing "given a keyed request → quota and network precede binding and projection"
    (let [before (room/deadline-seconds keyed (Instant/now))
          objects (:objects (attempt offered keyed nil))
          after (room/deadline-seconds keyed (Instant/now))
          pod (peek objects)
          spec (:spec pod)
          config (json/parse-string (get-in pod [:metadata :annotations (keyword room/config-annotation)]) true)]
      (is (= ["Namespace" "RoleBinding" "ResourceQuota" "NetworkPolicy" "NetworkPolicy"
              "LimitRange" "ServiceAccount" "RoleBinding" "Pod"] (mapv :kind objects)))
      (is (= "192.0.2.1/32" (get-in objects [4 :spec :egress 0 :to 0 :ipBlock :cidr])))
      (is (= "room-key-ns-uid-1" (get-in objects [7 :metadata :name])))
      (is (= "miniforge-room" (:serviceAccountName spec)))
      (is (= "room" (:current-context config)))
      (is (= fx/namespace-name (get-in config [:contexts 0 :context :namespace])))
      (is (= {:tokenFile (str room/mount-path "/token")} (get-in config [:users 0 :user])))
      (is (= [{:name "KUBECONFIG" :value (str room/mount-path "/config")}] (get-in spec [:containers 0 :env])))
      (is (= "4000m" (get-in objects [2 :spec :hard :requests.cpu])))
      (is (= "4000m" (get-in objects [2 :spec :hard :limits.cpu])))
      (is (= "20480Mi" (get-in objects [2 :spec :hard :limits.ephemeral-storage])))
      (is (= {:cpu "500m" :ephemeral-storage "256Mi"} (get-in objects [5 :spec :limits 0 :default])))
      (is (= [{:from [{:podSelector {}}]}] (get-in objects [3 :spec :ingress])))
      (is (= {(keyword room/label) "true"} (get-in objects [4 :spec :podSelector :matchLabels])))
      (is (false? (:automountServiceAccountToken spec)))
      (is (= 0 (:terminationGracePeriodSeconds spec)))
      (is (= 600 (get-in (peek (:volumes spec)) [:projected :sources 0 :serviceAccountToken :expirationSeconds])))
      (is (<= after (:activeDeadlineSeconds spec) before) "the seconds left in the lease when the pod was made")))
  (testing "given any failed setup step → no workload or later creation"
    (doseq [n (range 2 9)]
      (let [{:keys [objects last-step]} (attempt offered keyed n)]
        (is (= n (count objects)))
        (is (not= :outcome/applied (:step/outcome last-step)))))))

(deftest ^{:stratum 2} test-a-key-lasts-no-longer-than-the-rooms-longest-lease
  (let [now (Instant/now)
        lasting #(assoc keyed :environment/expires-at (.plusSeconds now %))
        longest (get-in offered [:kubernetes/room-limits :room/max-lease-seconds])]
    (testing "given a lease of exactly the longest → offered"
      (is (false? (room/unavailable? offered (lasting longest) now))))
    (testing "given a longer lease → refused at the probe and at provision, before any object"
      (is (true? (room/unavailable? offered (lasting (inc longest)) now)))
      (is (true? (room/unavailable? offered (assoc keyed :environment/expires-at (.plusMillis now (+ 500 (* 1000 longest)))) now))
          "half a second past the longest lease, which rounding down would hide")
      (let [calls (atom [])]
        (is (= [:anomalies.agent-environment/namespace-key-unavailable]
               (protocol/probe (kube/create-provider offered (fx/provider-runner calls [])) (lasting (* 2 longest)))))
        (is (every? #(= "config" (first (:args %))) @calls) "only the local kubeconfig read, no API call"))
      (is (empty? (:objects (attempt offered (lasting (* 2 longest)) nil)))))
    (testing "given no longest lease → invalid settings, and no key"
      (let [unbounded (update offered :kubernetes/room-limits dissoc :room/max-lease-seconds)]
        (is (some? (kube/settings-failure unbounded)))
        (is (true? (room/unavailable? unbounded (lasting 60) now)))))))

(deftest ^{:stratum 2} test-the-deadline-counts-from-after-the-room-is-set-up
  (let [checked (Instant/now)
        lease (assoc keyed :environment/expires-at (.plusSeconds checked 3600))
        later (fn [seconds] (let [reads (atom 0)] #(if (= 1 (swap! reads inc)) checked (.plusSeconds checked seconds))))
        sent #(:objects (attempt offered lease nil (later %)))]
    (testing "given time passing between the lease check and the pod → the deadline is what is left after"
      (is (= 3000 (get-in (peek (sent 600)) [:spec :activeDeadlineSeconds])))
      (is (= 1 (get-in (peek (sent 3599)) [:spec :activeDeadlineSeconds]))))
    (testing "given the lease ended by then → the workload step fails and no pod is sent"
      (let [{:keys [objects last-step]} (attempt offered lease nil (later 3600))]
        (is (not-any? #(= "Pod" (:kind %)) objects))
        (is (= [:step/workload :outcome/failed] ((juxt :step/name :step/outcome) last-step)))))))

(comment
  (attempt offered keyed nil)
  :rcf)
