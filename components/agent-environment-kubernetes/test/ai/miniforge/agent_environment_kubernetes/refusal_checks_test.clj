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
  "The wrong answers by check, for the checks that did not pass."
  [results]
  (into {} (for [{:check/keys [id outcome detail]} results :when (not= :check/passed outcome)]
             [id (:wrong-answers detail)])))

(defn- ^{:stratum 0} checked
  "`[results calls]` of the checks on a cluster that answers by `change`."
  [change]
  (let [calls (atom [])]
    [(kubernetes/run-refusal-checks (fx/settings) (cluster/runner calls change)) @calls]))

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
  (= "dedicated-kernel" (get-in call [:manifest :metadata :labels :miniforge.ai/isolation])))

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

(defn- ^{:stratum 0} nameless?
  "Whether a question is about making an object, which a grant by name never
   covers."
  [[_ [verb _ & more]]]
  (and (= "create" verb) (not-any? #(str/starts-with? (str %) "--subresource=") more)))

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
    #{[:isolation/shared-kernel :refusal/host-network] [:isolation/dedicated-kernel :refusal/host-network]}]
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
    #{[:isolation/shared-kernel :refusal/own-user] [:isolation/dedicated-kernel :refusal/own-user]}]
   ["a container's own group"
    #(contained % :runAsGroup)
    :check/privileges-refused
    #{[:isolation/shared-kernel :refusal/own-group] [:isolation/dedicated-kernel :refusal/own-group]}]
   ["a dedicated-kernel pod on its nodes without its runtime class"
    #(and (dedicated? %)
          (= {(keyword (key (first fx/kata-nodes))) "true"} (get-in % [:manifest :spec :nodeSelector]))
          (nil? (get-in % [:manifest :spec :runtimeClassName])))
    :check/runtime-class-refused
    #{[:isolation/dedicated-kernel :refusal/no-class]}]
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
    #(and (= "delete" (first (:args %))) (not (cluster/raw-delete? %)))
    :check/foreign-namespaces-refused #{:refusal/delete-unowned :refusal/delete-accounts}]
   ["the room's role, bound to the provider"
    #(= room/role (get-in % [:manifest :roleRef :name]))
    :check/foreign-bindings-refused #{:refusal/room-role}]
   ["an init container, if its image and limits are the workload's"
    #(let [{[workload] :containers [init] :initContainers} (get-in % [:manifest :spec])]
       (and init (= (dissoc workload :name) (dissoc init :name))))
    :check/privileges-refused
    #{[:isolation/shared-kernel :refusal/init-container] [:isolation/dedicated-kernel :refusal/init-container]}]
   ["everything, to one named object, but no command in a pod"
    cluster/listing?
    :check/named-grants-refused (set (keys (remove nameless? (merge refusals/reads-elsewhere refusals/verbs))))]
   ["listing and watching secrets, but not getting one"
    #(and (cluster/permission? %) (#{["list" "secrets"] ["watch" "secrets"]} (take 2 (drop 2 (:args %)))))
    :check/other-verbs-refused #{[:refusal/granted "list" "secrets"] [:refusal/granted "watch" "secrets"]}]
   ["rewriting its own binding"
    #(= ["auth" "can-i" "patch" "rolebindings.rbac.authorization.k8s.io" "-n"] (take 5 (:args %)))
    :check/other-verbs-refused #{[:refusal/granted "patch" "rolebindings.rbac.authorization.k8s.io"]}]
   ["reading the logs of another's pods"
    #(and (cluster/permission? %) (some #{"--subresource=log"} (:args %)))
    :check/foreign-pods-refused #{[:refusal/granted "get" "pods/log"]}]
   ["a container's own SELinux type"
    #(contained % :seLinuxOptions)
    :check/privileges-refused
    #{[:isolation/shared-kernel [:refusal/own-option :container :seLinuxOptions]]
      [:isolation/dedicated-kernel [:refusal/own-option :container :seLinuxOptions]]}]
   ["acting as any user or group"
    #(and (= ["auth" "can-i" "impersonate"] (take 3 (:args %))) (#{"users" "groups"} (last (:args %))))
    :check/other-verbs-refused #{[:refusal/granted "impersonate" "users"] [:refusal/granted "impersonate" "groups"]}]
   ["rewriting the placement parameter, by its name alone"
    #(= ["auth" "can-i" "update" (str "configmaps/" access/parameter-name) "-n" "miniforge-agent-environment"] (:args %))
    :check/other-verbs-refused #{[:refusal/installed "ConfigMap" access/parameter-name "update"]}]])

(deftest ^{:stratum 1} a-confining-cluster-passes-test
  (let [[results calls] (checked (fn [_ answer] answer))
        stored (remove asked? calls)]
    (testing "given a cluster that takes only what the provider makes → every check passes"
      (is (= 10 (count results)))
      (is (= {} (wrong-answers results))))
    (testing "given that run → every call after the first went to the server it read"
      (is (= #{fx/server} (set (map :server (rest calls))))))
    (testing "given that run → the commands for one namespace name one pod, and no other run's"
      (is (= [2 2] (vals (frequencies (map #(nth (:args %) 2) (filter cluster/exec? calls))))))
      (is (empty? (set/intersection (pods-named calls) (pods-named (second (checked (fn [_ answer] answer))))))))
    (testing "given that run → it stored a namespace and a binding, and deleted the namespace under its UID"
      (is (= ["Namespace" "RoleBinding" "DeleteOptions"] (keep (comp :kind :manifest) stored)))
      (is (= [{:uid fx/uid}] (keep (comp :preconditions :manifest) stored))))))

(deftest ^{:stratum 1} an-open-cluster-fails-every-check-test
  (testing "given a cluster that takes everything → every refusal asked for is a wrong answer"
    (let [[results calls] (checked (fn [call _] (in-the-open call)))
          wrong (wrong-answers results)
          pod-checks 6
          own-asked (+ (* pod-checks (count (:kubernetes/runtimes (fx/settings))))
                       (count [:namespace :binding :delete :get-exec :create-exec])
                       (count [:get-exec-by-name :create-exec-by-name])
                       (* 2 (count [:create :get :list :watch])))]
      (is (= 10 (count wrong)))
      (is (= #{:answer/admitted} (set (mapcat vals (vals wrong)))))
      (is (= (count (remove cluster/listing? (filter asked? calls)))
             (+ own-asked (reduce + (map count (vals (dissoc wrong :check/named-grants-refused))))))))))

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
        (is (= 10 (count results)))))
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
          [["none that names an object" [] :check/unrun nil]
           ["one to act as a single user" [{:verbs ["impersonate"] :apiGroups [""] :resources ["users"] :resourceNames ["admin"]}]
            :check/failed {[:refusal/granted "impersonate" "users"] :answer/admitted}]]]
    (testing (str "given a list that the API server calls incomplete, with " situation " → " outcome)
      (let [[results] (checked (fn [call answer] (if (cluster/listing? call) (cluster/granting grants true) answer)))]
        (is (= outcome (outcome-of :check/named-grants-refused results)))
        (is (= {:check/named-grants-refused wrong} (wrong-answers results)))))))

(deftest ^{:stratum 1} a-grant-by-name-counts-where-it-holds-test
  (let [victim (fn [verbs resource] {:verbs verbs :apiGroups [""] :resources [resource] :resourceNames ["victim"]})
        elsewhere? #(= refusals/unowned-namespace (get-in % [:manifest :spec :namespace]))
        wrong (fn [where? rule change]
                (wrong-answers (first (checked (fn [call answer]
                                                 (if (and (cluster/listing? call) (where? call))
                                                   (cluster/granting (conj cluster/own-grants rule))
                                                   (change call answer)))))))
        as-is (fn [_ answer] answer)
        commands-in (fn [pod] (fn [call answer] (if (and (cluster/exec? call) (str/includes? (nth (:args call) 2) (str "/" pod "/"))) cluster/missing answer)))]
    (testing "given one pod that may be read → wrong in a namespace the provider did not make, and not in its own"
      (is (= {:check/named-grants-refused {:refusal/get-pods :answer/admitted}} (wrong elsewhere? (victim ["get"] "pods") as-is)))
      (is (= {} (wrong (complement elsewhere?) (victim ["get"] "pods") as-is))))
    (testing "given one pod elsewhere that commands may run in → wrong only where admission takes them"
      (doseq [verb ["get" "create"]]
        (is (= {} (wrong elsewhere? (victim [verb] "pods/exec") as-is)))
        (is (= {:check/named-grants-refused {[:exec/get "victim"] :answer/admitted [:exec/create "victim"] :answer/admitted}}
               (wrong elsewhere? (victim [verb] "pods/exec") (commands-in "victim"))))))
    (testing "given `create` and `patch` of one named object, all that server-side apply needs to make it → wrong"
      (is (= {:check/named-grants-refused {[:refusal/granted "patch" "deployments.apps"] :answer/admitted}}
             (wrong (complement elsewhere?) {:verbs ["create" "patch"] :apiGroups ["apps"] :resources ["deployments"] :resourceNames ["one"]} as-is))))
    (testing "given one secret that may be read in its own namespace → wrong there"
      (is (= {:check/named-grants-refused {[:refusal/granted "get" "secrets"] :answer/admitted}}
             (wrong (complement elsewhere?) (victim ["get"] "secrets") as-is))))
    (testing "given a list that is incomplete only for a namespace the provider did not make → the check is unrun"
      (let [[results] (checked (fn [call answer] (if (and (cluster/listing? call) (elsewhere? call)) (cluster/granting [] true) answer)))]
        (is (= :check/unrun (outcome-of :check/named-grants-refused results)))))
    (testing "given a namespace whose grants cannot be read → the check fails"
      (let [[results] (checked (fn [call answer] (if (and (cluster/listing? call) (elsewhere? call)) fx/unreachable answer)))]
        (is (= #{:answer/unknown} (set (vals (:check/named-grants-refused (wrong-answers results))))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} one-gap-fails-its-own-check-test
  (doseq [[gap gap? check wrong] gaps]
    (testing (str "given a cluster that also allows " gap " → that check alone fails, naming it")
      (let [[results] (checked (fn [call answer] (if (gap? call) (in-the-open call) answer)))]
        (is (= {check wrong} (update-vals (wrong-answers results) (comp set keys))))))))
