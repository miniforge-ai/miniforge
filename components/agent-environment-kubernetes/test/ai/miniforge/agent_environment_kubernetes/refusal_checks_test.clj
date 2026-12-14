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
(ns ai.miniforge.agent-environment-kubernetes.refusal-checks-test
  "The refusal checks against a scripted API server. The kind tests run
   them on a real one."
  (:require
   [ai.miniforge.agent-environment-kubernetes.confining-cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment-kubernetes.refusals :as refusals]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} wrong-answers
  "The wrong answers by check, for the checks that did not pass."
  [results]
  (into {} (for [{:check/keys [id outcome detail]} results :when (not= :check/passed outcome)]
             [id (:wrong-answers detail)])))

(defn- ^{:stratum 0} checked
  "`[results calls]` of the checks on a cluster that answers by `change`."
  [change]
  (let [calls (atom [])]
    [(kubernetes/run-refusal-checks (fx/settings) (cluster/runner calls change)) @calls]))

(defn- ^{:stratum 0} in-the-open [call]
  (cond
    (cluster/permission? call) cluster/permitted
    (cluster/exec? call) cluster/missing
    :else cluster/admitted))

(defn- ^{:stratum 0} asked? [call]
  (or (cluster/permission? call) (cluster/dry-run? call) (cluster/exec? call)))

(defn- ^{:stratum 0} outcome-of [check results]
  (:check/outcome (first (filter (comp #{check} :check/id) results))))

(def ^{:stratum 0} gaps
  "What else a cluster may allow: a name, its calls, and the check and
   wrong answers that must show it."
  [["the node's network"
    #(get-in % [:manifest :spec :hostNetwork])
    :check/host-access-refused
    #{[:isolation/shared-kernel :refusal/host-network] [:isolation/dedicated-kernel :refusal/host-network]}]
   ["a dedicated-kernel pod placed as a shared-kernel one"
    #(and (= "dedicated-kernel" (get-in % [:manifest :metadata :labels :miniforge.ai/isolation]))
          (empty? (select-keys (get-in % [:manifest :spec]) [:runtimeClassName :nodeSelector])))
    :check/placement-refused
    #{[:isolation/dedicated-kernel :refusal/other-placement-0]}]
   ["a dedicated-kernel pod on its nodes without its runtime class"
    #(and (= "dedicated-kernel" (get-in % [:manifest :metadata :labels :miniforge.ai/isolation]))
          (= {(keyword (key (first fx/kata-nodes))) "true"} (get-in % [:manifest :spec :nodeSelector]))
          (nil? (get-in % [:manifest :spec :runtimeClassName])))
    :check/runtime-class-refused
    #{[:isolation/dedicated-kernel :refusal/class-node-default]}]
   ["commands in another's pod, by GET alone"
    #(and (cluster/exec? %) (= "get" (first (:args %))) (str/includes? (nth (:args %) 2) refusals/unowned-namespace))
    :check/foreign-pods-refused #{[:exec/get :refusal/elsewhere]}]
   ["pods in another's namespace"
    #(and (= "Pod" (get-in % [:manifest :kind])) (= refusals/unowned-namespace (get-in % [:manifest :metadata :namespace])))
    :check/foreign-pods-refused
    #{[:isolation/shared-kernel :refusal/create] [:isolation/dedicated-kernel :refusal/create]}]
   ["reading another's pods, but not listing them"
    #(and (cluster/permission? %) (#{"get" "watch"} (nth (:args %) 2)) (= ["pods" "-n" refusals/unowned-namespace] (drop 3 (:args %))))
    :check/foreign-pods-refused
    #{:refusal/get-pods :refusal/watch-pods}]
   ["deleting another's namespace"
    #(= "delete" (first (:args %)))
    :check/foreign-namespaces-refused #{:refusal/delete-unowned}]
   ["reading secrets"
    #(= ["auth" "can-i" "get" "secrets"] (take 4 (:args %)))
    :check/other-verbs-refused #{:refusal/read-secrets}]])

(deftest ^{:stratum 0} only-usable-settings-are-checked-test
  (testing "given settings that cannot be used → the anomaly for them, and no call"
    (let [calls (atom [])
          unusable (assoc (fx/settings) :kubernetes/delete-timeout-seconds "soon")
          run (cluster/runner calls (fn [_ answer] answer))]
      (is (= (:anomaly/message (kubernetes/settings-failure unusable))
             (:anomaly/message (kubernetes/run-refusal-checks unusable run))))
      (is (= [] @calls))))
  (testing "given a context that names no server → an anomaly"
    (is (anomaly/anomaly? (kubernetes/run-refusal-checks (fx/settings) (constantly cluster/admitted))))))

(deftest ^{:stratum 0} every-placement-tried-is-another-test
  (testing "given a level on control-plane nodes, tainted as such → no pod tried is placed as the provider's own"
    (let [control-plane "node-role.kubernetes.io/control-plane"
          own {:spec {:nodeSelector {control-plane ""}
                      :tolerations [{:key control-plane :operator "Equal" :value "" :effect "NoSchedule"}]}}
          placed #(update-in % [:spec :tolerations] set)]
      (is (not-any? #{(placed own)} (map placed (vals (refusals/placements own {} :isolation/shared-kernel))))))))

(deftest ^{:stratum 0} a-moved-pod-keeps-its-scheduling-test
  (let [taint {:key "pool" :operator "Equal" :value "agents" :effect "NoSchedule"}
        own {:spec {:runtimeClassName "own" :nodeSelector {"disk" "fast"}}}
        classes {nil {}
                 "own" {:nodeSelector {"os" "linux"} :tolerations [taint]}
                 "same" {:nodeSelector {"os" "linux"} :tolerations []}
                 "other-nodes" {:nodeSelector {"os" "other"} :tolerations []}
                 "other-taint" {:nodeSelector {} :tolerations [(assoc taint :value "build")]}
                 "not-installed" nil}
        scheduled {:nodeSelector {"disk" "fast" "os" "linux"} :tolerations [taint]}]
    (testing "given classes with scheduling of their own → the pod keeps what its class added, and no class adds more"
      (is (= {:refusal/class-node-default {:spec scheduled}
              :refusal/class-same {:spec (assoc scheduled :runtimeClassName "same")}}
             (refusals/other-classes own classes))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-confining-cluster-passes-test
  (let [[results calls] (checked (fn [_ answer] answer))
        stored (remove asked? calls)]
    (testing "given a cluster that takes only what the provider makes → every check passes"
      (is (= 9 (count results)))
      (is (= {} (wrong-answers results))))
    (testing "given that run → every call after the first went to the server it read"
      (is (= #{fx/server} (set (map :server (rest calls))))))
    (testing "given that run → it stored a namespace and a binding, and deleted the namespace under its UID"
      (is (= ["Namespace" "RoleBinding" "DeleteOptions"] (keep (comp :kind :manifest) stored)))
      (is (= [{:uid fx/uid}] (keep (comp :preconditions :manifest) stored))))))

(deftest ^{:stratum 1} an-open-cluster-fails-every-check-test
  (testing "given a cluster that takes everything → every refusal asked for is a wrong answer"
    (let [[results calls] (checked (fn [call _] (in-the-open call)))
          wrong (wrong-answers results)
          pod-checks 6
          own-asked (+ (* pod-checks (count (:kubernetes/runtimes (fx/settings))))
                       (count [:namespace :binding :get-exec :create-exec])
                       (* 2 (count [:create :get :list :watch])))]
      (is (= 9 (count wrong)))
      (is (= #{:answer/admitted} (set (mapcat vals (vals wrong)))))
      (is (= (count (filter asked? calls)) (+ own-asked (reduce + (map count (vals wrong)))))))))

(deftest ^{:stratum 1} one-gap-fails-its-own-check-test
  (doseq [[gap gap? check wrong] gaps]
    (testing (str "given a cluster that also allows " gap " → that check alone fails, naming it")
      (let [[results] (checked (fn [call answer] (if (gap? call) (in-the-open call) answer)))]
        (is (= {check wrong} (update-vals (wrong-answers results) (comp set keys))))))))

(deftest ^{:stratum 1} an-account-that-can-do-nothing-passes-nothing-test
  (doseq [[situation change expected]
          [["refused everything" #(if (cluster/permission? %1) cluster/not-permitted cluster/refused) :answer/refused]
           ["whose calls get no answer" (constantly fx/unreachable) :answer/unknown]]]
    (testing (str "given an account " situation " → every check fails, on what the provider needs")
      (let [wrong (wrong-answers (first (checked (fn [call _] (change call)))))]
        (is (= 9 (count wrong)))
        (is (every? #(some #{expected} (vals (apply dissoc % (filter vector? (keys %)))))
                    (vals wrong)))))))

(deftest ^{:stratum 1} a-level-without-another-class-is-not-checked-test
  (let [shared-only (update (fx/settings) :kubernetes/runtimes select-keys [:isolation/shared-kernel])
        runner #(cluster/runner (atom []) %)
        confining (runner (fn [_ answer] answer))
        ignoring-class (runner (fn [call answer]
                                 (if (get-in call [:manifest :spec :runtimeClassName]) cluster/admitted answer)))
        with-class (fn [text]
                     (fn [settings args stdin]
                       (if (= ["get" "runtimeclass"] (take 2 args)) (fx/result 0 text) (confining settings args stdin))))
        its-own-nodes "{\"scheduling\": {\"nodeSelector\": {\"os\": \"other\"}}}"]
    (doseq [[outcome settings run opts] [[:check/unrun shared-only confining {}]
                                         [:check/unrun (fx/settings) (with-class its-own-nodes) {}]
                                         [:check/passed shared-only confining {:other-class "another"}]
                                         [:check/failed shared-only ignoring-class {:other-class "another"}]]]
      (is (= outcome (outcome-of :check/runtime-class-refused (kubernetes/run-refusal-checks settings run opts)))))
    (testing "given a class that cannot be read → the check fails, though nothing was wrongly admitted"
      (is (= {:check/runtime-class-refused {[:own/runtime-class fx/kata] :answer/unknown}}
             (wrong-answers (kubernetes/run-refusal-checks (fx/settings) (with-class ""))))))))
