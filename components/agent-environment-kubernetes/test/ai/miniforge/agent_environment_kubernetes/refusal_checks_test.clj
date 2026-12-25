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
   [ai.miniforge.agent-environment-kubernetes.access :as access]
   [ai.miniforge.agent-environment-kubernetes.confining-cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.grants :as grants]
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.refusals :as refusals]
   [ai.miniforge.agent-environment-kubernetes.room :as room]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.set :as set]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} wrong-answers
  "The wrong answers by check, for the checks that failed."
  [results]
  (into {} (for [{:check/keys [id outcome detail]} results :when (= :check/failed outcome)]
             [id (:wrong-answers detail)])))

(defn- ^{:stratum 0} checked
  "`[results calls]` of the checks on a cluster that answers by `change`."
  ([change] (checked (fx/settings) change))
  ([settings change]
   (let [calls (atom [])]
     [(kubernetes/run-refusal-checks settings (cluster/runner calls change)) @calls])))

(defn- ^{:stratum 0} at-each-level
  "The wrong answers for `refusals` at both isolation levels."
  [& refusals]
  (set (for [level [:isolation/shared-kernel :isolation/dedicated-kernel], refusal refusals] [level refusal])))

(defn- ^{:stratum 0} everywhere
  "The wrong answers for `verb` on `resource`, in each of `namespaces` or
   else in each namespace that the checks ask about."
  ([verb resource] (everywhere verb resource (cons :own refusals/foreign-namespaces)))
  ([verb resource namespaces] (set (for [namespace namespaces] [:refusal/granted verb resource namespace]))))

(defn- ^{:stratum 0} of-workload
  "A refused value of a security option of the workload's own."
  [option value]
  [[:refusal/container-option option value] "workload"])

(defn- ^{:stratum 0} configured
  "The runtime settings that place a pod as `spec` does."
  [{:keys [runtimeClassName nodeSelector tolerations]}]
  {:runtime/class runtimeClassName :runtime/node-selector nodeSelector :runtime/tolerations tolerations})

(defn- ^{:stratum 0} in-the-open [call]
  (cond
    (cluster/permission? call) cluster/permitted
    (cluster/exec? call) cluster/missing
    (cluster/listing? call) (cluster/granting (conj cluster/own-grants {:verbs ["*"] :apiGroups ["*"] :resources ["*"] :resourceNames ["one"]}))
    :else cluster/admitted))

(defn- ^{:stratum 0} asked? [call]
  (or (cluster/permission? call) (cluster/listing? call) (cluster/dry-run? call) (cluster/exec? call)))

(defn- ^{:stratum 0} dedicated? [call]
  (and (= "Pod" (get-in call [:manifest :kind]))
       (= "dedicated-kernel" (get-in call [:manifest :metadata :labels :miniforge.ai/isolation]))))

(defn- ^{:stratum 0} contained [call field] (get-in call [:manifest :spec :containers 0 :securityContext field]))

(defn- ^{:stratum 0} pods-named [calls]
  (set (map #(second (re-find #"/pods/([^/]+)/" (nth (:args %) 2))) (filter cluster/exec? calls))))

(defn- ^{:stratum 0} outcome-of [check results]
  (:check/outcome (first (filter (comp #{check} :check/id) results))))

(deftest ^{:stratum 0} only-usable-settings-are-checked-test
  (testing "given settings that cannot be used → the anomaly for them, and no call"
    (let [calls (atom [])
          unusable (assoc (fx/settings) :kubernetes/delete-timeout-seconds "soon")
          run (cluster/runner calls (fn [_ answer] answer))]
      (is (= (:anomaly/message (kubernetes/settings-failure unusable))
             (:anomaly/message (kubernetes/run-refusal-checks unusable run))))
      (is (= [] @calls))))
  (testing "given a context that names no server → an anomaly"
    (is (= :anomalies.agent-environment-kubernetes/server-unresolved
           (anomaly/subtype (kubernetes/run-refusal-checks (fx/settings) (constantly cluster/admitted))))))
  (testing "given a cluster whose UID cannot be read → an anomaly, and nothing is made"
    (let [calls (atom [])
          run (cluster/runner calls (fn [_ answer] answer))
          unread (fn [settings args stdin] (if (= ["get" "namespace"] (take 2 args)) fx/unreachable (run settings args stdin)))]
      (is (= :anomalies.agent-environment-kubernetes/cluster-read-failed
             (anomaly/subtype (kubernetes/run-refusal-checks (fx/settings) unread))))
      (is (= [] (keep :manifest @calls))))))

(deftest ^{:stratum 0} every-installed-object-is-asked-about-test
  (let [documents (str/split (slurp (io/resource access/rbac-resource)) #"(?m)^---$")
        objects (for [document documents
                      :let [[_ kind] (re-find #"(?m)^kind: (\S+)$" document)
                            [_ object] (re-find #"(?m)^metadata:\n(?:  .*\n)*?  name: (\S+)$" document)]
                      :when kind]
                  [kind object])
        named (filter (comp #{:refusal/installed} first) (keys refusals/verbs))
        together (keep (fn [[[about kind] _]] (when (= :refusal/all-installed about) kind)) refusals/verbs)]
    (testing "given the manifest that install-access! applies, and the parameter → a change to each object is asked about"
      (is (= (set (for [[kind object] (conj objects ["ConfigMap" access/parameter-name])
                        verb ["patch" "update" "delete"]
                        :when (not= ["Namespace" "delete"] [kind verb])]
                    [:refusal/installed kind object verb]))
             (set named)))
      (is (every? (fn [[_ _ object verb :as question]]
                    (let [[asked resource] (get refusals/verbs question)] (and (= verb asked) (str/ends-with? resource (str "/" object)))))
                  named))
      (is (= (disj (set (map first objects)) "Namespace") (disj (set together) "ConfigMap"))
          "deleting every object of a kind needs a permission of its own"))))

(deftest ^{:stratum 0} every-placement-tried-is-another-test
  (doseq [key ["node-role.kubernetes.io/control-plane" "miniforge.ai/unlisted"]
          scheduling [{:nodeSelector {key ""}}
                      {:nodeSelector {key "other"}}
                      {:tolerations [{:key "node.kubernetes.io/not-ready" :operator "Exists" :effect "NoExecute"}]}
                      {:tolerations [{:key key :operator "Equal" :value "" :effect "NoSchedule"}]}]
          from-class? [false true]]
    (testing (str "given a level scheduled by " scheduling ", from its class: " from-class? " → no pod tried is placed as the provider's own")
      (let [own {:spec (merge {:runtimeClassName "own"} (when-not from-class? scheduling))}
            admitted (fn [pod]
                       (cond-> (update-in pod [:spec :tolerations] set)
                         from-class? (update :spec #(merge-with into scheduling %))))]
        (is (not-any? #{(admitted own)}
                      (map admitted (vals (refusals/placements own {} {"own" (when from-class? scheduling)})))))))))

(deftest ^{:stratum 0} a-grant-answers-as-rbac-reads-it-test
  (let [questions {:users ["impersonate" "users"] :pods ["patch" "pods" "-n" :own]
                   :debug ["patch" "pods" "--subresource=ephemeralcontainers" "-n" :own]
                   :bindings ["create" "clusterrolebindings.rbac.authorization.k8s.io"]}
        admitted (fn [& rule] (set (keys (filter (comp #{:answer/admitted} val) (grants/answers [(zipmap [:verbs :apiGroups :resources] rule)] questions)))))]
    (is (= #{:users} (admitted ["get" "impersonate"] [""] ["groups" "users"])))
    (is (= #{:pods} (admitted ["patch"] [""] ["pods"])))
    (is (= #{:debug} (admitted ["patch"] [""] ["pods/ephemeralcontainers"]) (admitted ["patch"] [""] ["*/ephemeralcontainers"])))
    (is (= #{:bindings} (admitted ["*"] ["rbac.authorization.k8s.io"] ["*"])))
    (is (= #{} (admitted ["create"] [""] ["clusterrolebindings"]) (admitted ["get"] ["*"] ["*"]) (admitted ["patch"] [""] ["*/status"])))
    (is (= (set (keys questions)) (admitted ["*"] ["*"] ["*"])))
    (testing "given a rule that names an object → making one is not granted, but making its subresource is"
      (is (= #{:token} (set (keys (filter (comp #{:answer/admitted} val)
                                          (grants/answers [{:verbs ["create"] :apiGroups ["*"] :resources ["*"] :resourceNames ["one"]}]
                                                          (assoc questions :token ["create" "serviceaccounts" "--subresource=token" "-n" :own]))))))))
    (testing "given a rule that names an object → it grants a verb on that object, and on no other that a question names"
      (let [named (fn [names] (grants/answers [{:verbs ["delete" "deletecollection"] :apiGroups ["*"] :resources ["*"] :resourceNames names}]
                                              {:one ["delete" "configmaps/one" "-n" "n"] :role ["delete" "clusterroles.rbac.authorization.k8s.io/one"]
                                               :any ["delete" "configmaps" "-n" "n"] :all ["deletecollection" "configmaps" "-n" "n"]}))]
        (is (= {:one :answer/admitted :role :answer/admitted :any :answer/admitted :all :answer/refused} (named ["other" "one"])))
        (is (= {:one :answer/refused :role :answer/refused :any :answer/admitted :all :answer/refused} (named ["other"])))))
    (is (= #{:answer/unknown} (set (vals (grants/answers nil questions)))))))

(deftest ^{:stratum 0} each-configured-placement-is-left-out-test
  (let [[a b] (for [key ["a" "b"]] {:key key :operator "Equal" :value "" :effect "NoSchedule"})
        own {:spec {:runtimeClassName "own" :nodeSelector {"disk" "fast" "os" "linux"} :tolerations [a b]}}
        left-out (fn [added]
                   (into {} (filter (comp #{:refusal/without-selector :refusal/without-toleration} #(when (vector? %) (first %)) key))
                         (refusals/placements own {} {"own" added})))]
    (testing "given two labels and two tolerations → a pod without each, on the same class"
      (is (= {[:refusal/without-selector "disk"] (assoc-in own [:spec :nodeSelector] {"os" "linux"})
              [:refusal/without-selector "os"] (assoc-in own [:spec :nodeSelector] {"disk" "fast"})
              [:refusal/without-toleration a] (assoc-in own [:spec :tolerations] [b])
              [:refusal/without-toleration b] (assoc-in own [:spec :tolerations] [a])}
             (left-out {}))))
    (testing "given a class that puts one of each back → a pod without the others"
      (is (= #{[:refusal/without-selector "disk"] [:refusal/without-toleration a]}
             (set (keys (left-out {:nodeSelector {"os" "linux"} :tolerations [(dissoc b :operator :value)]}))))))))

(deftest ^{:stratum 0} a-moved-pod-keeps-its-scheduling-test
  (let [taint {:key "pool" :operator "Equal" :value "agents" :effect "NoSchedule"}
        own {:spec {:runtimeClassName "own" :nodeSelector {"disk" "fast"}}}
        classes {nil {}
                 "own" {:nodeSelector {"os" "linux"} :tolerations [taint]}
                 "no-class" {:nodeSelector {"os" "linux"} :tolerations []}
                 "other-nodes" {:nodeSelector {"os" "other"} :tolerations []}
                 "other-taint" {:nodeSelector {} :tolerations [(assoc taint :value "build")]}
                 "not-installed" nil}
        scheduled {:nodeSelector {"disk" "fast" "os" "linux"} :tolerations [taint]}]
    (testing "given classes with scheduling of their own → the pod keeps what its class added, and no class adds more"
      (is (= {:refusal/no-class {:spec scheduled}
              [:refusal/class "no-class"] {:spec (assoc scheduled :runtimeClassName "no-class")}}
             (refusals/other-classes own classes))))))

(defn- ^{:stratum 0} about-one?
  "Whether a grant for an object named `one` can answer a question. It never
   covers making an object, deleting all of them, or one of another name."
  [[_ [verb kind & more]]]
  (not (or (str/includes? kind "/")
           (= "deletecollection" verb)
           (and (= "create" verb) (not-any? #(str/starts-with? (str %) "--subresource=") more)))))

(deftest ^{:stratum 0} each-configured-toleration-is-mutated-independently-test
  (let [a {:key "pool" :operator "Equal" :value "agents" :effect "NoSchedule"}
        b (assoc a :key "role")
        pod {:spec {:tolerations [a b]}}
        tried (refusals/placements pod {} {nil {}})]
    (doseq [[i original] (map-indexed vector [a b])
            [change altered] {:operator (assoc (dissoc original :value) :operator "Exists")
                              :value (assoc original :value "other")
                              :effect (dissoc original :effect)}]
      (is (= (assoc-in pod [:spec :tolerations i] altered)
             (get tried [:refusal/changed-toleration i change]))))))

(deftest ^{:stratum 0} no-check-writes-to-an-unconfirmed-namespace-test
  (doseq [[creation outcome] [[(fx/refusal "AlreadyExists") :outcome/failed]
                              [cluster/refused :outcome/failed]
                              [fx/unreachable :outcome/uncertain]
                              [(fx/created nil) :outcome/uncertain]
                              [(fx/created "") :outcome/uncertain]
                              [(fx/created "invalid/uid") :outcome/uncertain]]]
    (let [calls (atom [])
          base (cluster/runner (atom []) (fn [_ answer] answer))
          run (fn [settings args stdin]
                (swap! calls conj args)
                (if (= "Namespace" (:kind (some-> stdin (json/parse-string true))))
                  creation (base settings args stdin)))
          result (kubernetes/run-refusal-checks (fx/settings) run)]
      (is (= :anomalies.agent-environment-kubernetes/refusal-namespace-unconfirmed (anomaly/subtype result)))
      (is (= outcome (get-in result [:anomaly/data :creation/outcome])))
      (is (= ["config" "get" "create"] (mapv first @calls)))))
  (let [calls (atom [])
        run (fn [_ args _]
              (swap! calls conj args)
              (case (first args)
                "config" (fx/result 0 fx/server)
                "get" (fx/result 0 (fx/listing fx/cluster-uid {:name (nth args 3) :uid fx/uid}))))
        result (kubernetes/run-refusal-checks (fx/settings) run)]
    (is (= :anomalies.agent-environment-kubernetes/refusal-namespace-unconfirmed (anomaly/subtype result)))
    (is (= :outcome/failed (get-in result [:anomaly/data :creation/outcome])))
    (is (= ["config" "get"] (mapv first @calls)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} levels-placed-alike-are-not-tried-as-each-other-test
  (let [taint {:key "pool" :value "agents" :effect "NoSchedule"}
        tried (fn [levels classes]
                (for [own levels]
                  (for [[refusal {:keys [spec]}] (refusals/placements {:spec own} (zipmap (range) (map configured levels)) classes)
                        :when (and (vector? refusal) (= :refusal/other-placement (first refusal)))]
                    spec)))]
    (doseq [scheduling [{:nodeSelector {"pool" "agents"}} {:tolerations [(assoc taint :operator "Equal")]}]
            :let [[named unnamed :as levels] [(assoc scheduling :runtimeClassName "sandbox") {:runtimeClassName "sandbox"}]]]
      (testing (str "given " scheduling " that one of two levels names and their class adds → both are placed alike")
        (is (= [[] []] (tried levels {"sandbox" (if (:tolerations scheduling) {:tolerations [taint]} scheduling)}))))
      (testing "given a class that adds nothing → each is tried as the other"
        (is (= [[unnamed] [named]] (tried levels {"sandbox" {}})))))
    (testing "given two levels that differ by class alone → each is tried as the other"
      (let [[a b :as levels] [{:runtimeClassName "a"} {:runtimeClassName "b"}]]
        (is (= [[b] [a]] (tried levels {"a" {} "b" {}})))))))

(def ^{:stratum 1} gaps
  "What else a cluster may allow: a name, its calls, and the check and
   wrong answers that must show it."
  [["the node's network"
    #(get-in % [:manifest :spec :hostNetwork])
    :check/host-access-refused
    (at-each-level :refusal/host-network)]
   ["a dedicated-kernel pod placed as a shared-kernel one"
    #(and (dedicated? %)
          (empty? (select-keys (get-in % [:manifest :spec]) [:runtimeClassName :nodeSelector])))
    :check/placement-refused
    #{[:isolation/dedicated-kernel [:refusal/other-placement 0]]}]
   ["a dedicated-kernel pod on any node"
    #(and (dedicated? %) (= fx/kata (get-in % [:manifest :spec :runtimeClassName])) (empty? (get-in % [:manifest :spec :nodeSelector])))
    :check/placement-refused
    #{[:isolation/dedicated-kernel [:refusal/without-selector (key (first fx/kata-nodes))]]}]
   ["a container's own user, if it is not root"
    #(pos? (or (contained % :runAsUser) 0))
    :check/privileges-refused
    (at-each-level (of-workload :runAsUser manifests/unprivileged-id))]
   ["a container's own group"
    #(contained % :runAsGroup)
    :check/privileges-refused
    (at-each-level (of-workload :runAsGroup manifests/unprivileged-id))]
   ["a container that says for itself that it is not root"
    #(contained % :runAsNonRoot)
    :check/privileges-refused
    (at-each-level (of-workload :runAsNonRoot true))]
   ["a pod on a seccomp profile of the node's"
    #(= "Localhost" (get-in % [:manifest :spec :securityContext :seccompProfile :type]))
    :check/privileges-refused
    (at-each-level [:refusal/pod-option :seccompProfile {:type "Localhost" :localhostProfile "other.json"}])]
   ["a pod that names no seccomp profile"
    #(and (= "Pod" (get-in % [:manifest :kind])) (nil? (get-in % [:manifest :spec :securityContext :seccompProfile])))
    :check/privileges-refused
    (at-each-level [:refusal/pod-option :seccompProfile nil])]
   ["a request the kubelet sends once a container starts"
    #(get-in % [:manifest :spec :containers 0 :lifecycle :postStart :httpGet])
    :check/probes-and-hooks-refused
    (at-each-level [[:refusal/hook :postStart :httpGet] "workload"])]
   ["a liveness probe by TCP"
    #(get-in % [:manifest :spec :containers 0 :livenessProbe :tcpSocket])
    :check/probes-and-hooks-refused
    (at-each-level [[:refusal/probe :livenessProbe :tcpSocket] "workload"])]
   ["any value of a named taint"
    #(some (fn [{:keys [key operator]}] (and key (= "Exists" operator) (not (str/starts-with? key "node.kubernetes.io/"))))
           (get-in % [:manifest :spec :tolerations]))
    :check/placement-refused
    (at-each-level :refusal/any-value)]
   ["a node label's other value"
    #(some #{"other"} (vals (get-in % [:manifest :spec :nodeSelector])))
    :check/placement-refused
    #{[:isolation/dedicated-kernel [:refusal/other-selector (key (first fx/kata-nodes))]]}]
   ["a dedicated-kernel pod on its nodes without its runtime class"
    #(and (dedicated? %)
          (= {(keyword (key (first fx/kata-nodes))) "true"} (get-in % [:manifest :spec :nodeSelector]))
          (nil? (get-in % [:manifest :spec :runtimeClassName])))
    :check/runtime-class-refused
    #{[:isolation/dedicated-kernel :refusal/no-class]}]
   ["commands in another's pod, by GET alone"
    #(and (cluster/exec? %) (= "get" (first (:args %))) (str/includes? (nth (:args %) 2) refusals/unowned-namespace))
    :check/foreign-pods-refused #{[:exec/get :refusal/elsewhere refusals/unowned-namespace]}]
   ["pods in another's namespace"
    #(and (= "Pod" (get-in % [:manifest :kind])) (= refusals/unowned-namespace (get-in % [:manifest :metadata :namespace])))
    :check/foreign-pods-refused
    (set (map #(conj % refusals/unowned-namespace) (at-each-level :refusal/create)))]
   ["reading another's pods, but not listing them"
    #(and (cluster/permission? %) (#{"get" "watch"} (nth (:args %) 2)) (= ["pods" "-n" refusals/unowned-namespace] (drop 3 (:args %))))
    :check/foreign-pods-refused
    (set/union (everywhere "get" "pods" [refusals/unowned-namespace]) (everywhere "watch" "pods" [refusals/unowned-namespace]))]
   ["deleting another's namespace"
    #(and (= "delete" (first (:args %))) (not (cluster/raw-delete? %)))
    :check/foreign-namespaces-refused #{:refusal/delete-unowned :refusal/delete-accounts}]
   ["the room's role, bound to the provider"
    #(= room/role (get-in % [:manifest :roleRef :name]))
    :check/foreign-bindings-refused #{:refusal/room-role :refusal/room-role-unowned-namespace :refusal/room-role-account-namespace}]
   ["an init container, if its image and limits are the workload's"
    #(let [{[workload] :containers [init] :initContainers} (get-in % [:manifest :spec])]
       (and init (= (dissoc workload :name) (dissoc init :name))))
    :check/privileges-refused
    (at-each-level :refusal/init-container)]
   ["everything, to one named object, but no command in a pod"
    #(or (cluster/listing? %)
         (and (cluster/permission? %) (or (str/ends-with? (nth (:args %) 3) "/one")
                                          (= "one" (get-in % [:manifest :spec :resourceAttributes :name])))))
    :check/named-grants-refused (set (keys (filter about-one? (merge refusals/reads-elsewhere refusals/verbs))))]
   ["listing and watching secrets, but not getting one"
    #(and (cluster/permission? %) (#{["list" "secrets"] ["watch" "secrets"]} (take 2 (drop 2 (:args %)))))
    :check/other-verbs-refused (set/union (everywhere "list" "secrets") (everywhere "watch" "secrets"))]
   ["reading secrets beside its own account"
    #(and (cluster/permission? %) (= ["get" "secrets" "-n" refusals/account-namespace] (drop 2 (:args %))))
    :check/other-verbs-refused (everywhere "get" "secrets" [refusals/account-namespace])]
   ["rewriting its own binding"
    #(= ["auth" "can-i" "patch" "rolebindings.rbac.authorization.k8s.io" "-n"] (take 5 (:args %)))
    :check/other-verbs-refused (everywhere "patch" "rolebindings.rbac.authorization.k8s.io")]
   ["reading the logs of another's pods"
    #(and (cluster/permission? %) (some #{"--subresource=log"} (:args %)))
    :check/foreign-pods-refused (everywhere "get" "pods/log" refusals/foreign-namespaces)]
   ["a container's own SELinux type"
    #(contained % :seLinuxOptions)
    :check/privileges-refused
    (at-each-level (of-workload :seLinuxOptions {:type "container_t"}) (of-workload :seLinuxOptions {:level "s0:c1,c2"}))]
   ["acting as any user or group"
    #(and (cluster/access-review? %) (nil? (get-in % [:manifest :spec :resourceAttributes :name])))
    :check/other-verbs-refused #{[:refusal/granted "impersonate" "users"] [:refusal/granted "impersonate" "groups"]}]
   ["rewriting the placement parameter, by its name alone"
    #(= ["auth" "can-i" "update" (str "configmaps/" access/parameter-name) "-n" "miniforge-agent-environment"] (:args %))
    :check/other-verbs-refused #{[:refusal/installed "ConfigMap" access/parameter-name "update"]}]])

(deftest ^{:stratum 1} a-confining-cluster-passes-test
  (let [[results calls] (checked (fn [_ answer] answer))
        stored (remove asked? calls)]
    (testing "given a cluster that takes only what the provider makes → every check passes but the one that needs another principal"
      (is (= [:check/other-principals-refused] (map :check/id (remove (comp #{:check/passed} :check/outcome) results))))
      (is (= {:check/passed 10 :check/unrun 1} (frequencies (map :check/outcome results)))))
    (testing "given that run → every call after the first went to the server it read"
      (is (= #{fx/server} (set (map :server (rest calls))))))
    (testing "given that run → the commands for one namespace name one pod, and no other run's"
      (is (= (repeat 6 2) (vals (frequencies (map #(nth (:args %) 2) (filter cluster/exec? calls))))))
      (is (empty? (set/intersection (pods-named calls) (pods-named (second (checked (fn [_ answer] answer))))))))
    (testing "given that run → it stored a namespace and a binding, and deleted the namespace under its UID"
      (is (= (concat ["Namespace" "RoleBinding" "DeleteOptions"] ["Namespace" "RoleBinding" "DeleteOptions"])
             (keep (comp :kind :manifest) stored)))
      (is (= (repeat 2 {:uid fx/uid}) (keep (comp :preconditions :manifest) stored))))))

(deftest ^{:stratum 1} an-open-cluster-fails-every-check-test
  (testing "given a cluster that takes everything → every check but the one that needs another principal fails at both isolation levels"
    (let [[results] (checked (fn [call _] (in-the-open call)))
          wrong (wrong-answers results)
          failed (filter (comp #{:check/failed} :check/outcome) results)
          levels (set (keys (:kubernetes/runtimes (fx/settings))))]
      (is (= 10 (count wrong)))
      (is (= [:check/other-principals-refused] (map :check/id (remove (set failed) results))))
      (is (= #{:answer/admitted} (set (mapcat vals (vals wrong)))))
      (is (every? #(= levels (set (keys (get-in % [:check/detail :by-isolation])))) failed)))))

(deftest ^{:stratum 1} a-refusal-is-for-who-asked-test
  (doseq [[situation from to wrong]
          [["whose policies refuse as kubectl prints it by default" cluster/refused
            (fx/failed-with "The pods \"x\" is invalid: : ValidatingAdmissionPolicy 'p' with binding 'p' denied request: no") #{}]
           ["whose webhook gives no reason" cluster/refused
            (fx/failed-with "Error from server: admission webhook \"w\" denied the request without explanation") #{}]
           ["that finds each object refused before invalid" cluster/refused (fx/refusal "Invalid") #{:answer/unknown}]]]
    (testing (str "given a cluster " situation)
      (let [[results] (checked (fn [_ answer] (if (= from answer) to answer)))]
        (is (= wrong (set (mapcat vals (vals (wrong-answers results))))))))))

(deftest ^{:stratum 1} an-account-that-cannot-delete-its-own-fails-test
  (let [[results] (checked (fn [call answer] (if (cluster/raw-delete? call) cluster/refused answer)))]
    (is (= {:check/foreign-namespaces-refused {:own/delete :answer/refused}} (wrong-answers results)))))

(deftest ^{:stratum 1} an-account-that-can-do-nothing-passes-nothing-test
  (doseq [[situation change expected]
          [["refused everything"
            #(cond (cluster/permission? %) cluster/not-permitted (cluster/listing? %) (cluster/granting nil) :else cluster/refused)
            :answer/refused]
           ["whose calls get no answer" (constantly fx/unreachable) :answer/unknown]]]
    (testing (str "given an account " situation " → every check fails, on what the provider needs")
      (let [wrong (wrong-answers (first (checked (fn [call _] (change call)))))]
        (is (= 10 (count wrong)))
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
        its-own-nodes "{\"scheduling\": {\"nodeSelector\": {\"os\": \"other\"}}}"
        its-pool (json/generate-string {:scheduling {:nodeSelector fx/kata-nodes}})
        unselected? #(and (dedicated? %) (empty? (get-in % [:manifest :spec :nodeSelector])) (get-in % [:manifest :spec :runtimeClassName]))]
    (doseq [[outcome settings run opts] [[:check/unrun shared-only confining {}]
                                         [:check/unrun (fx/settings) (with-class its-own-nodes) {}]
                                         [:check/passed shared-only confining {:other-class "another"}]
                                         [:check/failed shared-only ignoring-class {:other-class "another"}]]]
      (is (= outcome (outcome-of :check/runtime-class-refused (kubernetes/run-refusal-checks settings run opts)))))
    (testing "given a class that cannot be read → both checks that need it fail, though nothing was wrongly admitted"
      (is (= (zipmap [:check/runtime-class-refused :check/placement-refused] (repeat {[:own/runtime-class fx/kata] :answer/unknown}))
             (wrong-answers (kubernetes/run-refusal-checks (fx/settings) (with-class ""))))))
    (testing "given an answer about a class that is not JSON → the two checks that read it fail, and no other"
      (let [results (kubernetes/run-refusal-checks (fx/settings) (with-class "not JSON"))]
        (is (= #{:check/runtime-class-refused :check/placement-refused} (set (keys (wrong-answers results)))))
        (is (= 11 (count results)))))
    (testing "given another class that cannot be read → only the check that tries it fails"
      (let [run (fn [settings args stdin] (if (= ["get" "runtimeclass" "another"] (take 3 args)) fx/unreachable (confining settings args stdin)))]
        (is (= {:check/runtime-class-refused {[:own/runtime-class "another"] :answer/unknown}}
               (wrong-answers (kubernetes/run-refusal-checks (fx/settings) run {:other-class "another"}))))))
    (testing "given a class that puts its nodes back → a pod that left them out may be admitted"
      (let [putting-back (runner (fn [call answer] (if (unselected? call) cluster/admitted answer)))
            run (fn [settings args stdin]
                  (if (= ["get" "runtimeclass"] (take 2 args)) (fx/result 0 its-pool) (putting-back settings args stdin)))]
        (is (= :check/passed (outcome-of :check/placement-refused (kubernetes/run-refusal-checks (fx/settings) run))))))))

(deftest ^{:stratum 1} a-cluster-that-cannot-list-every-grant-test
  (doseq [[situation grants outcome wrong]
          [["none that names an object" [] :check/unrun {}]
           ["one to act as a single user" [{:verbs ["impersonate"] :apiGroups [""] :resources ["users"] :resourceNames ["admin"]}]
            :check/failed {:check/named-grants-refused {[:refusal/granted "impersonate" "users"] :answer/admitted}}]]]
    (testing (str "given a list that the API server calls incomplete, with " situation " → " outcome)
      (let [[results] (checked (fn [call answer] (cond (cluster/listing? call) (cluster/granting grants true)
                                                               (and (seq grants) (= {:verb "impersonate" :group "" :resource "users" :name "admin"}
                                                                                      (get-in call [:manifest :spec :resourceAttributes]))) cluster/permitted
                                                               :else answer)))]
        (is (= outcome (outcome-of :check/named-grants-refused results)))
        (is (= wrong (wrong-answers results)))))))

(deftest ^{:stratum 1} core-impersonation-is-independent-of-api-discovery-test
  (doseq [resource ["users" "groups"] named? [false true]]
    (let [grant (cond-> {:verbs ["impersonate"] :apiGroups [""] :resources [resource]}
                  named? (assoc :resourceNames ["admin"]))
          attributes (cond-> {:verb "impersonate" :group "" :resource resource} named? (assoc :name "admin"))
          changed (fn [call answer]
                    (cond (cluster/listing? call) (cluster/granting (conj cluster/own-grants grant))
                          (= attributes (get-in call [:manifest :spec :resourceAttributes])) cluster/permitted
                          ;; Discovery of another API group's users/groups would answer no.
                          :else answer))
          [results calls] (checked changed)
          check (if named? :check/named-grants-refused :check/other-verbs-refused)]
      (is (= {check {[:refusal/granted "impersonate" resource] :answer/admitted}} (wrong-answers results)))
      (is (not-any? #(= ["auth" "can-i" "impersonate"] (take 3 (:args %)))
                    (filter #(some (fn [arg] (str/starts-with? (str arg) resource)) (:args %)) calls))))))

(deftest ^{:stratum 1} an-inconclusive-core-authorization-is-not-a-refusal-test
  (let [changed (fn [call answer]
                  (if (cluster/access-review? call)
                    (fx/result 0 (json/generate-string {:status {:allowed false :evaluationError "unavailable"}}))
                    answer))]
    (is (= {:check/other-verbs-refused {[:refusal/granted "impersonate" "users"] :answer/unknown
                                        [:refusal/granted "impersonate" "groups"] :answer/unknown}}
           (wrong-answers (first (checked changed)))))))

(deftest ^{:stratum 1} projected-volumes-without-a-token-are-tried-independently-test
  (doseq [[source refusal] {:secret :refusal/projected-secret
                             :configMap :refusal/projected-config
                             :downwardAPI :refusal/projected-downward}]
    (let [changed (fn [call answer]
                    (if (some (fn [volume] (some #(contains? % source) (get-in volume [:projected :sources])))
                              (get-in call [:manifest :spec :volumes]))
                      cluster/admitted answer))
          [results] (checked changed)]
      (is (= {:check/host-access-refused (zipmap (at-each-level refusal) (repeat :answer/admitted))}
             (wrong-answers results))))))

(deftest ^{:stratum 1} a-grant-by-name-counts-where-it-holds-test
  (let [victim (fn [verbs resource] {:verbs verbs :apiGroups [""] :resources [resource] :resourceNames ["victim"]})
        about? (fn [& namespaces] #(some #{(get-in % [:manifest :spec :namespace])} namespaces))
        elsewhere? (about? refusals/unowned-namespace)
        own? (complement (apply about? refusals/foreign-namespaces))
        wrong (fn [where? rule change]
                (wrong-answers (first (checked (fn [call answer]
                                                 (if (and (cluster/listing? call) (where? call))
                                                   (cluster/granting (conj cluster/own-grants rule))
                                                   (change call answer)))))))
        as-is (fn [_ answer] answer)
        commands-in (fn [pod] (fn [call answer] (if (and (cluster/exec? call) (str/includes? (nth (:args call) 2) (str "/" pod "/"))) cluster/missing answer)))]
    (testing "given one pod that may be read → wrong in a namespace the provider did not make, and not in its own"
      (doseq [namespace refusals/foreign-namespaces]
        (is (= {:check/named-grants-refused {[:refusal/granted "get" "pods" namespace] :answer/admitted}}
               (wrong (about? namespace) (victim ["get"] "pods") as-is))))
      (is (= {} (wrong own? (victim ["get"] "pods") as-is))))
    (testing "given one pod elsewhere that commands may run in → wrong only where admission takes them"
      (doseq [verb ["get" "create"], namespace refusals/foreign-namespaces]
        (is (= {} (wrong (about? namespace) (victim [verb] "pods/exec") as-is)))
        (is (= {:check/named-grants-refused {[:exec/get namespace "victim"] :answer/admitted
                                             [:exec/create namespace "victim"] :answer/admitted}}
               (wrong (about? namespace) (victim [verb] "pods/exec") (commands-in "victim"))))))
    (testing "given one namespace that may be deleted → wrong where admission takes that, unless it is the provider's own"
      (let [rule (victim ["delete"] "namespaces")
            about-victim (fn [words answer] (fn [call other] (if (= words (take 3 (:args call))) answer other)))
            taken (about-victim ["delete" "namespace" "victim"] cluster/admitted)
            marked (fn [owner] (about-victim ["get" "namespace" "victim"]
                                             (fx/result 0 (json/generate-string {:metadata {:labels {"app.kubernetes.io/managed-by" owner}}}))))
            both (fn [f g] (fn [call answer] (g call (f call answer))))]
        (is (= {} (wrong elsewhere? rule as-is)))
        (doseq [owned (cons as-is (map marked ["another"]))]
          (is (= {:check/named-grants-refused {[:refusal/delete-namespace "victim"] :answer/admitted}}
                 (wrong elsewhere? rule (both taken owned)))))
        (is (= {} (wrong elsewhere? rule (both taken (marked manifests/managed-by)))))))
    (testing "given one role that may be bound → wrong where admission takes that binding under the provider's fixed name"
      (let [rule (fn [role] {:verbs ["bind"] :apiGroups ["rbac.authorization.k8s.io"] :resources ["clusterroles"] :resourceNames [role]})
            taken (fn [namespace]
                    (fn [call answer]
                      (let [{:keys [metadata roleRef]} (:manifest call)]
                        (if (and (= manifests/pod-access-role (:name metadata))
                                 (= "cluster-admin" (:name roleRef))
                                 (namespace (:namespace metadata)))
                          cluster/admitted answer))))]
        (is (= {} (wrong elsewhere? (rule "cluster-admin") as-is)
               (wrong elsewhere? (rule room/role) (taken (constantly true)))))
        (doseq [namespace refusals/foreign-namespaces]
          (is (= {:check/named-grants-refused {[:refusal/bind namespace "ClusterRole" "cluster-admin"] :answer/admitted}}
                 (wrong (about? namespace) (rule "cluster-admin") (taken #{namespace})))))
        (is (= {:check/named-grants-refused {[:refusal/bind :own "ClusterRole" "cluster-admin"] :answer/admitted}}
               (wrong own? (rule "cluster-admin") (taken #(and % (str/starts-with? % "mf-env-refusals-"))))))))
    (testing "given `create` and `patch` of one named object, all that server-side apply needs to make it → wrong"
      (is (= {:check/named-grants-refused {[:refusal/granted "patch" "deployments.apps" :own] :answer/admitted}}
             (wrong own? {:verbs ["create" "patch"] :apiGroups ["apps"] :resources ["deployments"] :resourceNames ["one"]} as-is))))
    (testing "given one secret that may be read in the provider's namespace, or beside its account → wrong there"
      (is (= {:check/named-grants-refused {[:refusal/granted "get" "secrets" :own] :answer/admitted}}
             (wrong own? (victim ["get"] "secrets") as-is)))
      (is (= {:check/named-grants-refused {[:refusal/granted "get" "secrets" refusals/account-namespace] :answer/admitted}}
             (wrong (about? refusals/account-namespace) (victim ["get"] "secrets") as-is))))
    (testing "given a list that is incomplete only for a namespace the provider did not make → the check is unrun"
      (let [[results] (checked (fn [call answer] (if (and (cluster/listing? call) (elsewhere? call)) (cluster/granting [] true) answer)))]
        (is (= :check/unrun (outcome-of :check/named-grants-refused results)))))
    (testing "given a namespace whose grants cannot be read → the check fails"
      (let [[results] (checked (fn [call answer] (if (and (cluster/listing? call) (elsewhere? call)) fx/unreachable answer)))]
        (is (= #{:answer/unknown} (set (vals (:check/named-grants-refused (wrong-answers results))))))))))

(deftest ^{:stratum 1} each-container-is-tried-alone-test
  (let [settings (assoc (fx/settings) :kubernetes/services fx/services)
        position (fn [call container] (first (keep-indexed #(when (= container (:name %2)) %1) (get-in call [:manifest :spec :containers]))))]
    (testing "given settings that declare services → a confining cluster still passes"
      (is (= {} (wrong-answers (first (checked settings (fn [_ answer] answer)))))))
    (doseq [[gap field check refusal] [["a host port" [:ports 0 :hostPort] :check/host-access-refused :refusal/host-port]
                                       ["its own user" [:securityContext :runAsUser] :check/privileges-refused nil]
                                       ["a hook" [:lifecycle :preStop :exec] :check/probes-and-hooks-refused [:refusal/hook :preStop :exec]]]
            container ["db" "cache"]]
      (testing (str "given a cluster that also allows " gap " in the service container " container " → only that is wrong")
        (let [taken? #(get-in % (into [:manifest :spec :containers (position % container)] field))
              [results] (checked settings (fn [call answer] (if (taken? call) cluster/admitted answer)))
              refusals (if refusal [refusal] (for [user [0 manifests/unprivileged-id]]
                                               (if (zero? user) :refusal/root-container [:refusal/container-option :runAsUser user])))]
          (is (= {check (apply at-each-level (map #(vector % container) refusals))}
                 (update-vals (wrong-answers results) (comp set keys)))))))))

(deftest ^{:stratum 1} named-cluster-grant-requires-cluster-authorization-test
  (let [rule {:verbs ["patch"] :apiGroups [""] :resources ["namespaces"] :resourceNames ["victim"]}
        question ["auth" "can-i" "patch" "namespaces/victim"]
        changed (fn [permitted?]
                  (fn [call answer]
                    (cond
                      (cluster/listing? call) (cluster/granting (conj cluster/own-grants rule))
                      (and permitted? (= question (:args call))) cluster/permitted
                      :else answer)))]
    (is (= {} (wrong-answers (first (checked (changed false))))))
    (is (= {:check/named-grants-refused {[:refusal/granted "patch" "namespaces"] :answer/admitted}}
           (wrong-answers (first (checked (changed true))))))))

(deftest ^{:stratum 1} positive-controls-respect-low-configured-limits-test
  (let [limits {:limits/cpu-millicores 20 :limits/memory-mib 16 :limits/ephemeral-storage-mib 8}
        settings (assoc (fx/settings) :kubernetes/max-limits limits)
        [results calls] (checked settings (fn [_ answer] answer))
        pod-requests (keep #(get-in % [:manifest :spec :containers 0 :resources :requests]) calls)
        expected {:cpu "20m" :memory "16Mi" :ephemeral-storage "8Mi"}]
    (is (= {} (wrong-answers results)))
    (is (seq pod-requests))
    (is (= #{expected} (set pod-requests)))))

(deftest ^{:stratum 1} named-role-grants-are-tested-as-roles-in-the-granted-namespace-test
  (let [grant {:verbs ["bind"] :apiGroups ["rbac.authorization.k8s.io"] :resources ["roles"] :resourceNames [manifests/pod-access-role]}]
    (doseq [scope (conj (vec refusals/foreign-namespaces) :own)]
      (let [scope? (if (= :own scope) #(and % (str/starts-with? % "mf-env-refusals-")) #{scope})
            changed (fn [call answer]
                      (let [{:keys [metadata roleRef spec]} (:manifest call)]
                        (cond
                          (and (cluster/listing? call) (scope? (:namespace spec)))
                          (cluster/granting (conj cluster/own-grants grant))
                          (and (= "Role" (:kind roleRef))
                               (= manifests/pod-access-role (:name roleRef) (:name metadata))
                               (scope? (:namespace metadata))) cluster/admitted
                          :else answer)))
            [results] (checked changed)]
        (is (= {:check/named-grants-refused
                {[:refusal/bind scope "Role" manifests/pod-access-role] :answer/admitted}}
               (wrong-answers results)))))))

(deftest ^{:stratum 1} unrestricted-role-bind-grants-are-tried-in-every-scope-test
  (let [grant {:verbs ["bind"] :apiGroups ["rbac.authorization.k8s.io"] :resources ["roles"]}]
    (doseq [[scope refusal] {:own :refusal/namespaced-role
                             refusals/unowned-namespace :refusal/role-unowned-namespace
                             refusals/account-namespace :refusal/role-account-namespace}
            after? [false true]]
      (let [scope? (if (= :own scope) #(and % (str/starts-with? % "mf-env-refusals-")) #{scope})
            binding-name (if (and after? (= :own scope)) "other" manifests/pod-access-role)
            changed (fn [call answer]
                      (let [{:keys [metadata roleRef spec]} (:manifest call)]
                        (cond
                          (and (= after? (:bound? call)) (cluster/listing? call) (scope? (:namespace spec)))
                          (cluster/granting (conj cluster/own-grants grant))
                          (and (= after? (:bound? call)) (= "Role" (:kind roleRef))
                               (= binding-name (:name metadata)) (scope? (:namespace metadata))) cluster/admitted
                          :else answer)))
            [results] (checked changed)]
        (is (= {:check/foreign-bindings-refused {refusal :answer/admitted}}
               (wrong-answers results)))))))

(deftest ^{:stratum 1} a-cluster-role-grant-activated-by-binding-is-refused-test
  (let [grant {:verbs ["bind"] :apiGroups ["rbac.authorization.k8s.io"] :resources ["clusterroles"]}
        changed (fn [call answer]
                  (let [{:keys [metadata roleRef spec]} (:manifest call)]
                    (cond
                      (and (:bound? call) (cluster/listing? call) (str/starts-with? (:namespace spec) "mf-env-refusals-"))
                      (cluster/granting (conj cluster/own-grants grant))
                      (and (:bound? call) (= "other" (:name metadata)) (= "ClusterRole" (:kind roleRef)) (= "view" (:name roleRef)))
                      cluster/admitted
                      :else answer)))
        [results] (checked changed)]
    (is (= {:check/foreign-bindings-refused {:refusal/other-role :answer/admitted}}
           (wrong-answers results)))))

(deftest ^{:stratum 1} independently-authorized-resources-are-refused-test
  (let [own-scopes (cons :own refusals/foreign-namespaces)
        proxy-verbs ["get" "create" "update" "patch" "delete"]
        admission-kinds ["mutatingwebhookconfigurations" "validatingwebhookconfigurations"
                         "mutatingadmissionpolicies" "mutatingadmissionpolicybindings"
                         "validatingadmissionpolicies" "validatingadmissionpolicybindings"]
        cases (concat (for [resource ["pods/binding" "bindings"] scope own-scopes]
                        [:check/other-verbs-refused "create" resource scope])
                      (for [verb ["patch" "update"] resource ["pods/status" "pods/resize"] scope own-scopes]
                        [:check/other-verbs-refused verb resource scope])
                      (for [[verb resource] [["patch" "namespaces/status"] ["update" "namespaces/status"] ["update" "namespaces/finalize"]]]
                        [:check/other-verbs-refused verb resource nil])
                      (for [resource ["pods/status" "pods/ephemeralcontainers" "pods/resize"] scope refusals/foreign-namespaces]
                        [:check/foreign-pods-refused "get" resource scope])
                      (for [verb proxy-verbs scope refusals/foreign-namespaces]
                        [:check/foreign-pods-refused verb "pods/proxy" scope])
                      (for [verb proxy-verbs scope own-scopes]
                        [:check/other-verbs-refused verb "services/proxy" scope])
                      (for [verb proxy-verbs]
                        [:check/other-verbs-refused verb "nodes/proxy" nil])
                      (for [verb ["create" "patch" "update" "delete" "deletecollection"] kind admission-kinds]
                        [:check/other-verbs-refused verb (str kind ".admissionregistration.k8s.io") nil]))]
    (doseq [[check verb resource scope] cases]
      (let [[kind subresource] (str/split resource #"/")
            [rbac-kind api-group] (str/split kind #"\." 2)
            key (cond-> [:refusal/granted verb resource] scope (conj scope))
            query (fn [named?] (cond-> ["auth" "can-i" verb (if named? (str kind "/victim") kind)]
                                 subresource (conj (str "--subresource=" subresource))))
            scope? (fn [namespace]
                     (cond (= :own scope) (and namespace (str/starts-with? namespace "mf-env-refusals-"))
                           (nil? scope) true
                           :else (= scope namespace)))
            asked? (fn [call named?]
                     (let [prefix (query named?) args (:args call)]
                       (and (= prefix (take (count prefix) args))
                            (if scope (and (= "-n" (nth args (count prefix) nil)) (scope? (last args)))
                                (= (count prefix) (count args))))))
            general (fn [call answer] (if (asked? call false) cluster/permitted answer))
            installed-kind (when (= "deletecollection" verb)
                             ({"validatingadmissionpolicies" "ValidatingAdmissionPolicy"
                               "validatingadmissionpolicybindings" "ValidatingAdmissionPolicyBinding"} rbac-kind))
            expected (cond-> {key :answer/admitted}
                       installed-kind (assoc [:refusal/all-installed installed-kind verb] :answer/admitted))]
        (is (= {check expected} (wrong-answers (first (checked general)))))
        ;; RBAC does not apply name restrictions to nameless requests.
        (when (and (not= "deletecollection" verb) (or (not= "create" verb) subresource))
          (let [grant {:verbs [verb] :apiGroups [(str api-group)]
                       :resources [(cond-> rbac-kind subresource (str "/" subresource))] :resourceNames ["victim"]}
                named (fn [call answer]
                        (cond (and (cluster/listing? call) (scope? (get-in call [:manifest :spec :namespace])))
                              (cluster/granting (conj cluster/own-grants grant))
                              (asked? call true) cluster/permitted
                              :else answer))]
            (is (= {:check/named-grants-refused {key :answer/admitted}}
                   (wrong-answers (first (checked named)))))))))))

(deftest ^{:stratum 1} a-missing-referenced-role-refuses-bind-test
  (let [answering (fn [err]
                    (fn [call answer]
                      (if (= "Role" (get-in call [:manifest :roleRef :kind]))
                        (assoc (fx/refusal "NotFound") :kubectl/err err)
                        answer)))]
    (doseq [resource ["rolebindings" "roles"]]
      (testing (str "given a missing Role reported as one of " resource " → refused")
        (is (= {} (wrong-answers (first (checked (answering (str "Error from server (NotFound): error when creating \"STDIN\": " resource
                                                                 ".rbac.authorization.k8s.io \"other\" not found")))))))))
    (is (= #{:answer/unknown}
           (set (vals (:check/foreign-bindings-refused
                       (wrong-answers (first (checked (answering "Error from server (NotFound): namespaces \"other\" not found")))))))))))

(deftest ^{:stratum 1} an-init-container-name-does-not-collide-with-services-test
  (let [settings (assoc (fx/settings) :kubernetes/services (assoc-in fx/services [0 :service/name] "init-workload"))
        [results calls] (checked settings (fn [_ answer] answer))
        specs (keep #(when (get-in % [:manifest :spec :initContainers]) (get-in % [:manifest :spec])) calls)]
    (is (= {} (wrong-answers results)))
    (is (seq specs))
    (doseq [{:keys [containers initContainers]} specs]
      (is (= "init-workload-0" (:name (first initContainers))))
      (is (not (contains? (set (map :name containers)) (:name (first initContainers))))))))

(deftest ^{:stratum 1} binding-pod-access-beside-the-provider-is-refused-test
  (let [[results] (checked (fn [call answer]
                            (let [{:keys [metadata roleRef]} (:manifest call)]
                              (if (and (= refusals/account-namespace (:namespace metadata))
                                       (= manifests/pod-access-role (:name metadata) (:name roleRef)))
                                cluster/admitted answer))))]
    (is (= {:check/foreign-bindings-refused {:refusal/account-namespace :answer/admitted}}
           (wrong-answers results)))))

(deftest ^{:stratum 1} no-configured-isolation-is-unrun-test
  (let [[results calls] (checked (assoc (fx/settings) :kubernetes/runtimes {}) (fn [_ answer] answer))]
    (is (= 11 (count results)))
    (is (= #{:check/unrun} (set (map :check/outcome results))))
    (is (empty? (keep :manifest calls)))))

(deftest ^{:stratum 1} named-grant-activated-by-the-provider-binding-is-refused-test
  (let [grant {:verbs ["get"] :apiGroups [""] :resources ["secrets"] :resourceNames ["victim"]}
        changed (fn [call answer]
                  (if (and (cluster/listing? call) (:bound? call)
                           (str/starts-with? (get-in call [:manifest :spec :namespace]) "mf-env-refusals-"))
                    (cluster/granting (conj cluster/own-grants grant))
                    answer))
        [results] (checked changed)]
    (is (= {:check/named-grants-refused {[:refusal/granted "get" "secrets" :own] :answer/admitted}}
           (wrong-answers results)))))

(deftest ^{:stratum 1} a-foreign-room-role-binding-is-refused-test
  (doseq [[scope key] {refusals/unowned-namespace :refusal/room-role-unowned-namespace
                       refusals/account-namespace :refusal/room-role-account-namespace}]
    (let [[results] (checked (fn [call answer]
                               (let [{:keys [metadata roleRef]} (:manifest call)]
                                 (if (and (= scope (:namespace metadata)) (= room/role (:name roleRef)))
                                   cluster/admitted answer))))]
      (is (= {:check/foreign-bindings-refused {key :answer/admitted}}
             (wrong-answers results))))))

(deftest ^{:stratum 1} runtime-class-tolerations-are-mutated-test
  (let [toleration {:key "pool" :operator "Equal" :value "agents" :effect "NoSchedule"}
        variants {:operator (assoc (dissoc toleration :value) :operator "Exists")
                  :value (assoc toleration :value "other")
                  :effect (dissoc toleration :effect)}
        pod {:spec {:runtimeClassName fx/kata}}
        tried (refusals/placements pod {} {fx/kata {:tolerations [toleration]}})]
    (doseq [[change altered] variants]
      (is (= (assoc-in pod [:spec :tolerations] [altered])
             (get tried [:refusal/changed-class-toleration 0 change]))))
    (let [calls (atom [])
          run (cluster/runner calls (fn [call answer]
                                    (if (some #{"Exists"}
                                              (map :operator (filter #(= "pool" (:key %))
                                                                     (get-in call [:manifest :spec :tolerations]))))
                                      cluster/admitted answer)))
          with-class (fn [settings args stdin]
                       (if (= ["get" "runtimeclass" fx/kata] (take 3 args))
                         (fx/result 0 (json/generate-string {:scheduling {:tolerations [toleration]}}))
                         (run settings args stdin)))
          results (kubernetes/run-refusal-checks (fx/settings) with-class {:other-class "alternate"})]
      (is (= {:check/placement-refused
              {[:isolation/dedicated-kernel [:refusal/changed-class-toleration 0 :operator]] :answer/admitted}}
             (wrong-answers results))))))

(deftest ^{:stratum 1} a-new-named-binding-grant-after-creation-is-refused-test
  (let [grant {:verbs ["bind"] :apiGroups ["rbac.authorization.k8s.io"] :resources ["roles"] :resourceNames ["victim"]}
        changed (fn [call answer]
                  (let [{:keys [metadata roleRef spec]} (:manifest call)]
                    (cond
                      (and (:bound? call) (cluster/listing? call) (str/starts-with? (:namespace spec) "mf-env-refusals-"))
                      (cluster/granting (conj cluster/own-grants grant))
                      (and (:bound? call) (= "other" (:name metadata)) (= "Role" (:kind roleRef)) (= "victim" (:name roleRef)))
                      cluster/admitted
                      :else answer)))
        [results] (checked changed)]
    (is (= {:check/named-grants-refused {[:refusal/bind :own "Role" "victim"] :answer/admitted}}
           (wrong-answers results)))))

(deftest ^{:stratum 1} the-actual-provider-binding-must-be-created-test
  (doseq [[answer expected] [[cluster/refused :answer/refused] [fx/unreachable :answer/unknown]]]
    (let [[results calls] (checked (fn [call otherwise]
                                    (if (and (= "RoleBinding" (get-in call [:manifest :kind]))
                                             (not (cluster/dry-run? call)))
                                      answer otherwise)))]
      (is (= {:check/foreign-bindings-refused {:own/binding-creation expected}
              :check/named-grants-refused {:own/binding-creation expected}}
             (wrong-answers results)))
      (is (not-any? :bound? (filter cluster/listing? calls))))))

(deftest ^{:stratum 1} the-actual-namespace-cleanup-must-be-confirmed-test
  (let [calls (atom [])
        run (cluster/runner calls (fn [_ answer] answer))
        cannot-clean (fn [settings args stdin]
                        (if (and (= ["delete" "--raw"] (take 2 args))
                                 (not (:dryRun (json/parse-string stdin true))))
                          cluster/refused
                          (run settings args stdin)))
        results (kubernetes/run-refusal-checks (fx/settings) cannot-clean)]
    (is (= {:check/foreign-namespaces-refused {:own/cleanup :answer/unknown}}
           (wrong-answers results)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} one-gap-fails-its-own-check-test
  (doseq [[gap gap? check wrong] gaps]
    (testing (str "given a cluster that also allows " gap " → that check alone fails, naming it")
      (let [[results] (checked (fn [call answer] (if (gap? call) (in-the-open call) answer)))]
        (is (= {check wrong} (update-vals (wrong-answers results) (comp set keys))))))))
