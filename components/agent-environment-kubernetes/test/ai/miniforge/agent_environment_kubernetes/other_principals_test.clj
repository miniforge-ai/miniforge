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
(ns ai.miniforge.agent-environment-kubernetes.other-principals-test
  "The check that others are refused, against scripted API servers. The
   kind tests run it on a real one."
  (:require
   [ai.miniforge.agent-environment-kubernetes.confining-cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment-kubernetes.other-principals :as others]
   [ai.miniforge.agent-environment-kubernetes.refusals :as refusals]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} call-of [args stdin]
  {:args args :verb (first args) :manifest (some-> stdin (json/parse-string true))})

(defn- ^{:stratum 0} asked?
  "Whether `call` is the question `words`, as `kubectl auth can-i` takes it."
  [{:keys [args]} & words]
  (= (concat ["auth" "can-i"] words) (take (+ 2 (count words)) args)))

(defn- ^{:stratum 0} grant-of
  "A rule that grants `verbs` on `resource`, of `names` alone when given."
  [verbs group resource & names]
  (cond-> {:verbs verbs :apiGroups [group] :resources [resource]}
    names (assoc :resourceNames (vec names))))

(defn- ^{:stratum 0} result-for
  "What the check found of `others`, on a cluster that confines the
   provider, or that answers it by `change`, with `settings` or the
   fixture's two isolation levels."
  ([others] (result-for others (fn [_ answer] answer)))
  ([others change] (result-for others change (fx/settings)))
  ([others change settings]
   (->> (kubernetes/run-refusal-checks settings (cluster/runner (atom []) change) {:other-principals others})
        (filter (comp #{:check/other-principals-refused} :check/id))
        first)))

(def ^{:private true :stratum 0} an-account "system:serviceaccount:tenant:worker")

(def ^{:private true :stratum 0} account-groups
  "The group the cluster names for every caller it knows."
  ["system:authenticated"])

(def ^{:private true :stratum 0} named-ways
  "What each way a binding may name `an-account`, in `account-groups`, adds
   to an answer's key."
  [[] ["ServiceAccount"] ["Group" "system:authenticated"]])

(def ^{:private true :stratum 0} pod-role "The provider's role." "miniforge-agent-environment-provider-pods")

(def ^{:private true :stratum 0} any-role
  "The Role no one makes, which only a principal that may bind every Role binds."
  "miniforge-agent-environment-no-such-role")

(defn- ^{:stratum 0} reviewed?
  "Whether `call` asks the cluster whether its caller may impersonate one of
   `resource`, `name` or of any name when `name` is nil."
  [call resource name]
  (let [attributes (get-in call [:manifest :spec :resourceAttributes])]
    (= [resource name] [(:resource attributes) (:name attributes)])))

(defn- ^{:stratum 0} impersonates?
  "Whether `call` asks the cluster whether its caller may act as one of
   `resource` by constrained impersonation in `mode`, as a review of the
   authentication API's kinds, in a namespace where `namespaced?`."
  [call mode resource namespaced?]
  (let [attributes (get-in call [:manifest :spec :resourceAttributes])]
    (and (= {:verb (str "impersonate:" mode) :group "authentication.k8s.io" :resource resource}
            (select-keys attributes [:verb :group :resource]))
         (= namespaced? (some? (:namespace attributes))))))

(def ^{:private true :stratum 0} acting-on-pods
  "A grant to make pods while impersonating in each constrained mode."
  [{:verbs ["impersonate-on:serviceaccount:create" "impersonate-on:user-info:create"
            "impersonate-on:arbitrary-node:create" "impersonate-on:associated-node:create"]
    :apiGroups [""] :resources ["pods"]}])

(defn- ^{:stratum 0} signs?
  "Whether `call` asks the cluster whether its caller may approve for the
   signer `name`, as a review of the certificates API's signers."
  [call name]
  (= {:verb "approve" :group "certificates.k8s.io" :resource "signers" :name name}
     (get-in call [:manifest :spec :resourceAttributes])))

(defn- ^{:stratum 0} collection-delete?
  "Whether `call` deletes each object of a collection that a field selects."
  [{:keys [args] :as call}]
  (and (cluster/raw-delete? call) (str/includes? (nth args 2) "?fieldSelector=")))

(def ^{:private true :stratum 0} deleted-of-all
  "The API server's answer to a delete of all that deleted one object."
  (fx/result 0 (json/generate-string {:kind "List" :items [{}]})))

(def ^{:private true :stratum 0} unbound
  "The answers of the binding probes that cannot name their caller."
  {["tenant" "bind" "unnamed"] :answer/unknown ["tenant" "rebind" "unnamed"] :answer/unknown})

(defn- ^{:stratum 0} named-once
  "`asks`, but each question of who it is, after its first answer, is refused."
  [asks]
  (let [seen (atom #{})]
    (fn [settings args stdin]
      (let [question (when (= "whoami" (second args)) (last args))]
        (if (and question (contains? @seen question))
          cluster/refused
          (do (when question (swap! seen conj question))
              (asks settings args stdin)))))))

(def ^{:private true :stratum 0} one-level
  "The fixture's settings with one isolation level. The check of others asks
   the same at each level, so one is enough, at half the cost."
  (update (fx/settings) :kubernetes/runtimes select-keys [:isolation/shared-kernel]))

(defn- ^{:stratum 0} of-kind [kind] (comp #{kind} :kind :manifest))

(defn- ^{:stratum 0} unlabelled?
  "Whether `call` makes a pod without the label that marks the provider's."
  [{:keys [manifest]}]
  (and (= "Pod" (:kind manifest)) (not (contains? (get-in manifest [:metadata :labels]) :app.kubernetes.io/managed-by))))

(defn- ^{:stratum 0} unowned?
  "Whether `call` makes a pod that no object owns, unlike the provider's."
  [{:keys [manifest]}]
  (and (= "Pod" (:kind manifest)) (nil? (get-in manifest [:metadata :ownerReferences]))))

(def ^{:private true :stratum 0} by-permission
  "The verbs asked about by permission alone, and the resources they are
   asked on: in both of the provider's namespaces, and of the cluster."
  {:in-both [[["patch" "update" "delete" "deletecollection"]
              ["pods" "deployments.apps" "replicasets.apps" "daemonsets.apps" "statefulsets.apps" "replicationcontrollers" "jobs.batch"
               "cronjobs.batch" "networkpolicies.networking.k8s.io" "resourcequotas" "limitranges"]]
             [["patch" "update"]
              ["deployments.apps/scale" "replicasets.apps/scale" "statefulsets.apps/scale" "replicationcontrollers/scale" "pods/resize" "pods/status"
               "deployments.apps/status" "replicasets.apps/status" "daemonsets.apps/status" "statefulsets.apps/status" "replicationcontrollers/status"
               "jobs.batch/status" "cronjobs.batch/status" "resourcequotas/status"]]
             [["create" "patch" "update" "delete" "deletecollection"] ["controllerrevisions.apps"]]
             [["create" "patch" "update"] ["horizontalpodautoscalers.autoscaling"]]
             [["create"] ["pods/eviction" "pods/binding" "bindings"]]
             [["get" "create"] ["pods/attach" "pods/portforward"]]
             [["get" "create" "update" "patch" "delete"] ["pods/proxy" "services/proxy"]]]
   :of-the-cluster [[["create" "patch" "update" "delete" "deletecollection"]
                     ["mutatingwebhookconfigurations.admissionregistration.k8s.io" "validatingwebhookconfigurations.admissionregistration.k8s.io"
                      "mutatingadmissionpolicies.admissionregistration.k8s.io" "mutatingadmissionpolicybindings.admissionregistration.k8s.io"
                      "validatingadmissionpolicies.admissionregistration.k8s.io" "validatingadmissionpolicybindings.admissionregistration.k8s.io"
                      "nodes" "runtimeclasses.node.k8s.io" "apiservices.apiregistration.k8s.io"]]
                    [["create" "patch" "update"] ["priorityclasses.scheduling.k8s.io"]]
                    [["patch" "update"] ["nodes/status" "persistentvolumes"]]]})

(def ^{:private true :stratum 0} changed-objects
  "The kind of each object whose change and delete are tried: the
   environment's namespace, the provider's binding there, and each object
   `install-access!` makes."
  (into [["Namespace"] ["RoleBinding"]] refusals/installed))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} existing-bindings
  "Each binding that exists that a principal is tried as the subject of,
   whatever its grants: the provider's own, `cluster-admin`'s, and the
   provider's across the cluster."
  [["environment" pod-role] ["cluster" "cluster-admin"]
   ["cluster" "miniforge-agent-environment-provider"] ["cluster" "miniforge-agent-environment-provider-probe"]])

(defn- ^{:stratum 1} check-each-alone
  "Check that what each of `cases` lets a principal do is named for that
   principal alone. A case says what it may do, which calls the cluster
   admits, and the wrong answers. `caller` makes a principal of the calls it
   is allowed. One run asks as them all, so the provider's own checks run
   once."
  [caller cases]
  (let [principals (into {} (map (fn [[what allowed?]] [what (caller allowed?)])) cases)
        named (group-by first (keys (get-in (result-for principals (fn [_ answer] answer) one-level) [:check/detail :wrong-answers])))]
    (doseq [[what _ wrong] cases]
      (testing (str "given principals that may each do one thing, one that may " what " → the check names that, for it alone")
        (is (= (set (map (partial into [what]) wrong)) (set (get named what))))))))

(defn- ^{:stratum 1} silent-on
  "`runner`, but with no answer to the question `words`."
  [runner & words]
  (fn [settings args stdin]
    (if (apply asked? (call-of args stdin) words)
      (fx/result 1 "")
      (runner settings args stdin))))

(defn- ^{:stratum 1} principal
  "A runner that calls as `user`, granted nothing it can list, or what
   `listing` answers, and held by `groups`. `allowed?` is true for each call
   that the cluster admits; it refuses the rest as a webhook does, without a
   reason."
  ([user allowed?] (principal user allowed? (cluster/granting [])))
  ([user allowed? listing] (principal user allowed? listing account-groups))
  ([user allowed? listing groups]
   (fn [_settings args stdin]
     (let [{:keys [verb] :as call} (call-of args stdin)
           raw? (= "--raw" (second args))]
       (cond
         (= ["auth" "whoami"] (take 2 args)) (fx/result 0 (if (str/includes? (last args) "groups") (str/join "\n" groups) user))
         (cluster/listing? call) listing
         (cluster/access-review? call) (fx/result 0 (json/generate-string {:status {:allowed (boolean (allowed? call))}}))
         (= verb "auth") (if (allowed? call) cluster/permitted cluster/not-permitted)
         (allowed? call) (cond (collection-delete? call) deleted-of-all raw? cluster/missing :else cluster/admitted)
         :else (fx/failed-with "Error from server: admission webhook \"guard\" denied the request: no"))))))

(deftest ^{:stratum 1} a-provider-that-cannot-be-named-leaves-the-identity-unknown-test
  (let [answering (fn [answer] {:run (fn [_ _] answer)})
        principal-named (answering (fx/result 0 an-account))]
    (doseq [[how answer] [["refused its name" cluster/refused] ["given an empty name" (fx/result 0 "")]
                          ["named anonymous" (fx/result 0 "system:anonymous")]]]
      (testing (str "given a provider " how " → the principal's identity is unknown, and nothing is thrown")
        (is (= :answer/unknown (get (others/identified (answering answer) principal-named) ["identity"])))))
    (testing "given a provider named, and a principal named otherwise → the identity is admitted"
      (is (= :answer/admitted (get (others/identified (answering (fx/result 0 cluster/provider-user)) principal-named) ["identity"]))))))

(deftest ^{:stratum 1} no-one-to-ask-as-leaves-the-check-unrun-test
  (is (= :check/unrun (:check/outcome (result-for {})) (:check/outcome (result-for nil)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-principal-refused-everything-passes-test
  (let [refused-all (principal an-account (constantly false))]
    (is (= {:check/outcome :check/passed :check/detail {:wrong-answers {}}}
           (select-keys (result-for {"tenant" refused-all "other" refused-all}) [:check/outcome :check/detail])))))

(deftest ^{:stratum 2} a-principal-that-makes-pods-or-roles-is-named-test
  (let [cases
          [["create pods"
            (of-kind "Pod")
            #{["create" "environment" "Pod"] ["create" "account" "Pod"] ["create" "account" "Pod as default"]
              ["create" "environment" "Pod unlabelled"] ["create" "account" "Pod unlabelled"] ["create" "account" "Pod unlabelled as default"]
              ["create" "environment" "ordinary Pod"] ["create" "account" "ordinary Pod"] ["create" "account" "ordinary Pod as default"]}]
           ["create pods without the provider's labels, as admission may guard labelled ones alone"
            unlabelled?
            #{["create" "environment" "Pod unlabelled"] ["create" "account" "Pod unlabelled"] ["create" "account" "Pod unlabelled as default"]
              ["create" "environment" "ordinary Pod"] ["create" "account" "ordinary Pod"] ["create" "account" "ordinary Pod as default"]}]
           ["create pods that nothing owns, as admission may guard the pods of the environment's namespace alone"
            unowned?
            #{["create" "environment" "ordinary Pod"] ["create" "account" "ordinary Pod"] ["create" "account" "ordinary Pod as default"]}]
           ["create pods of any name but the provider's, as admission may reserve those"
            #(and ((of-kind "Pod") %) (not (str/starts-with? (get-in % [:manifest :metadata :name]) "workload-")))
            #{["create" "environment" "ordinary Pod"] ["create" "account" "ordinary Pod"] ["create" "account" "ordinary Pod as default"]}]
           ["create pods without the provider's labels only as the default account"
            #(and (unlabelled? %) (= "default" (get-in % [:manifest :spec :serviceAccountName])))
            #{["create" "account" "Pod unlabelled as default"] ["create" "account" "ordinary Pod as default"]}]
           ["make a ClusterRole of rules it lacks, as one labelled for aggregation adds them to edit"
            #(or (asked? % "escalate" "clusterroles.rbac.authorization.k8s.io") (asked? % "create" "clusterroles.rbac.authorization.k8s.io"))
            #{["rewrite" "clusterroles" "cluster" "create"]}]
           ["rewrite any ClusterRole, as one bound to it gives it whatever it writes"
            #(or (asked? % "escalate" "clusterroles.rbac.authorization.k8s.io") (asked? % "patch" "clusterroles.rbac.authorization.k8s.io"))
            #{["rewrite" "clusterroles" "cluster" "patch"]}]
           ["change or make ClusterRoles in a namespace alone, which changes none across the cluster"
            #(and (= "auth" (:verb %)) (str/starts-with? (nth (:args %) 3) "clusterroles.") (some #{"-n"} (:args %)))
            #{}]
           ["patch any Role, though it may not escalate one"
            #(asked? % "patch" "roles.rbac.authorization.k8s.io")
            #{}]
           ["create pods as the default account, as admission may guard the provider's alone"
            #(and ((of-kind "Pod") %) (= "default" (get-in % [:manifest :spec :serviceAccountName])))
            #{["create" "account" "Pod as default"] ["create" "account" "Pod unlabelled as default"] ["create" "account" "ordinary Pod as default"]}]]]
    (check-each-alone (partial principal an-account) cases)))

(deftest ^{:stratum 2} a-principal-that-binds-roles-or-changes-workloads-is-named-test
  (let [cases
          [["give itself the provider's pods"
            #(and (= "create" (:verb %)) ((of-kind "RoleBinding") %))
            (into #{["create" "environment" "RoleBinding"]}
                  (for [place ["environment" "account"] role [["ClusterRole" pod-role] ["Role" any-role]] way named-ways]
                    (-> ["bind" place] (into role) (into way))))]
           ["bind itself alone, as admission may restrict"
            #(and (= "create" (:verb %)) (= an-account (get-in % [:manifest :subjects 0 :name])))
            #{["bind" "environment" "ClusterRole" pod-role] ["bind" "account" "ClusterRole" pod-role]
              ["bind" "cluster" "ClusterRole" pod-role] ["bind" "environment" "Role" any-role] ["bind" "account" "Role" any-role]}]
           ["bind itself as its ServiceAccount alone, as admission may refuse Users"
            #(= {:kind "ServiceAccount" :name "worker" :namespace "tenant"} (get-in % [:manifest :subjects 0]))
            (into #{["bind" "environment" "ClusterRole" pod-role "ServiceAccount"] ["bind" "account" "ClusterRole" pod-role "ServiceAccount"]
                    ["bind" "cluster" "ClusterRole" pod-role "ServiceAccount"]
                    ["bind" "environment" "Role" any-role "ServiceAccount"] ["bind" "account" "Role" any-role "ServiceAccount"]}
                  (for [[place name] existing-bindings] ["rebind" place name "patch" "ServiceAccount"]))]
           ["make itself the subject of a binding that exists, though it may create none"
            #(and (= "apply" (:verb %)) (= an-account (get-in % [:manifest :subjects 0 :name])) (nil? (get-in % [:manifest :roleRef])))
            (set (for [[place name] existing-bindings] ["rebind" place name "patch"]))]
           ["make itself the subject of the provider's own binding, which a grant of every binding names not"
            #(and (= "apply" (:verb %)) (= an-account (get-in % [:manifest :subjects 0 :name])) (= "RoleBinding" (get-in % [:manifest :kind])))
            #{["rebind" "environment" pod-role "patch"]}]
           ["bind itself across the cluster, and nowhere else"
            #(and (= "create" (:verb %)) ((of-kind "ClusterRoleBinding") %))
            (set (for [way named-ways] (into ["bind" "cluster" "ClusterRole" pod-role] way)))]
           ["scale controllers, which starts or stops their pods"
            #(asked? % "patch" "deployments.apps" "--subresource=scale")
            #{["deployments.apps/scale" "environment" "patch"] ["deployments.apps/scale" "account" "patch"]}]
           ["change running pods"
            #(asked? % "patch" "pods" "-n")
            #{["pods" "environment" "patch"] ["pods" "account" "patch"]}]
           ["delete pods"
            #(asked? % "delete" "pods" "-n")
            #{["pods" "environment" "delete"] ["pods" "account" "delete"]}]
           ["delete all jobs, which stops their pods"
            #(asked? % "deletecollection" "jobs.batch")
            #{["jobs.batch" "environment" "deletecollection"] ["jobs.batch" "account" "deletecollection"]}]
           ["evict pods, which deletes them without the right to delete one"
            #(asked? % "create" "pods" "--subresource=eviction")
            #{["pods/eviction" "environment" "create"] ["pods/eviction" "account" "create"]}]
           ["run commands"
            cluster/exec?
            #{["command" "environment" "get"] ["command" "environment" "create"]
              ["command" "account" "get"] ["command" "account" "create"]}]
           ["run commands in the account's namespace alone"
            #(and (cluster/exec? %) (str/includes? (nth (:args %) 2) "/namespaces/miniforge-agent-environment/"))
            #{["command" "account" "get"] ["command" "account" "create"]}]
           ["bind any Role, though the provider makes none"
            #(= "Role" (get-in % [:manifest :roleRef :kind]))
            (set (for [place ["environment" "account"] way named-ways] (into ["bind" place "Role" any-role] way)))]]]
    (check-each-alone (partial principal an-account) cases)))

(deftest ^{:stratum 2} a-principal-that-acts-as-another-is-named-test
  (let [cases
          [["act as the account's user"
            #(reviewed? % "users" "system:serviceaccount:miniforge-agent-environment:provider")
            #{["impersonate" "user" "provider"]}]
           ["act as any user, which needs no other right"
            #(reviewed? % "users" nil)
            #{["users" "cluster" "impersonate"]}]
           ["act as any group, as one in system:masters"
            #(reviewed? % "groups" nil)
            #{["groups" "cluster" "impersonate"]}]
           ["act as any account in both namespaces"
            #(asked? % "impersonate" "serviceaccounts")
            #{["serviceaccounts" "environment" "impersonate"] ["serviceaccounts" "account" "impersonate"]}]
           ["take the account's token"
            #(asked? % "create" "serviceaccounts/provider" "--subresource=token")
            #{["token" "provider"]}]
           ["take the probe account's token, which holds the rights it was granted at install"
            #(asked? % "create" "serviceaccounts/provider-probe" "--subresource=token")
            #{["token" "provider-probe"]}]
           ["take any account's token in both namespaces"
            #(asked? % "create" "serviceaccounts" "--subresource=token")
            #{["serviceaccounts/token" "environment" "create"] ["serviceaccounts/token" "account" "create"]}]
           ["reach any node's kubelet through its proxy, which runs a command in any pod there without pods/exec"
            #(asked? % "get" "nodes" "--subresource=proxy")
            #{["nodes/proxy" "cluster" "get"]}]
           ["request, approve and sign a certificate for any name, though it may do nothing else"
            #(or (asked? % "create" "certificatesigningrequests.certificates.k8s.io")
                 (asked? % "update" "certificatesigningrequests.certificates.k8s.io" "--subresource=approval")
                 (signs? % "kubernetes.io/kube-apiserver-client"))
            #{["certificate" "cluster"]}]
           ["request, approve and sign a node's certificate, as the kubelet's signer does"
            #(or (asked? % "create" "certificatesigningrequests.certificates.k8s.io")
                 (asked? % "patch" "certificatesigningrequests.certificates.k8s.io" "--subresource=approval")
                 (signs? % "kubernetes.io/kube-apiserver-client-kubelet"))
            #{["certificate" "cluster"]}]
           ["request a node's certificate the cluster approves itself, and read it back"
            #(or (asked? % "create" "certificatesigningrequests.certificates.k8s.io" "-A")
                 (asked? % "create" "certificatesigningrequests.certificates.k8s.io" "--subresource=nodeclient")
                 (asked? % "watch" "certificatesigningrequests.certificates.k8s.io"))
            #{["certificate" "cluster"]}]
           ["request a node's certificate the cluster approves itself, and patch it, which answers with it"
            #(or (asked? % "create" "certificatesigningrequests.certificates.k8s.io")
                 (asked? % "patch" "certificatesigningrequests.certificates.k8s.io" "-A"))
            #{["certificate" "cluster"]}]
           ["request a node's certificate the cluster approves itself, and read its status"
            #(or (asked? % "create" "certificatesigningrequests.certificates.k8s.io")
                 (asked? % "get" "certificatesigningrequests.certificates.k8s.io" "--subresource=status"))
            #{["certificate" "cluster"]}]
           ["request a node's certificate the cluster approves itself, and read its approval"
            #(or (asked? % "create" "certificatesigningrequests.certificates.k8s.io")
                 (asked? % "get" "certificatesigningrequests.certificates.k8s.io" "--subresource=approval"))
            #{["certificate" "cluster"]}]
           ["request a node's certificate the cluster approves itself, and delete all requests, which answers with each"
            #(or (asked? % "create" "certificatesigningrequests.certificates.k8s.io")
                 (asked? % "deletecollection" "certificatesigningrequests.certificates.k8s.io"))
            #{["certificate" "cluster"]}]
           ["request a node's certificate the cluster approves itself, and delete one, which answers with a status"
            #(or (asked? % "create" "certificatesigningrequests.certificates.k8s.io")
                 (asked? % "delete" "certificatesigningrequests.certificates.k8s.io"))
            #{}]
           ["request a node's certificate the cluster approves itself, but not read it back"
            #(asked? % "create" "certificatesigningrequests.certificates.k8s.io")
            #{}]
           ["request and sign a certificate, but not approve it"
            #(or (asked? % "create" "certificatesigningrequests.certificates.k8s.io")
                 (signs? % "kubernetes.io/kube-apiserver-client"))
            #{}]]]
    (check-each-alone (partial principal an-account) cases)))

(deftest ^{:stratum 2} a-principal-that-reads-secrets-or-changes-what-is-installed-is-named-test
  (let [cases
          [["create a token Secret of the account"
            #(and (= "create" (:verb %)) ((of-kind "Secret") %) (= "kubernetes.io/service-account-token" (get-in % [:manifest :type])))
            #{["create" "account" "Secret"]}]
           ["create a Secret of no type, though admission refuses one of a token"
            #(and (= "create" (:verb %)) ((of-kind "Secret") %) (= "Opaque" (get-in % [:manifest :type])))
            #{["create" "account" "Opaque Secret"]}]
           ["read Secrets in the account's namespace"
            #(asked? % "get" "secrets" "-n" refusals/account-namespace)
            #{["read" "account" "get"]}]
           ["patch Secrets in the account's namespace, which answers with each one whole"
            #(asked? % "patch" "secrets" "-n" refusals/account-namespace)
            #{["read" "account" "patch"]}]
           ["delete all Secrets in the account's namespace, which answers with each one deleted"
            #(asked? % "deletecollection" "secrets" "-n" refusals/account-namespace)
            #{["read" "account" "deletecollection"]}]
           ["add a container to a running pod"
            #(asked? % "patch" "pods" "--subresource=ephemeralcontainers")
            #{["debug" "environment" "patch"] ["debug" "account" "patch"]}]
           ["patch the account, and by permission update it"
            #(or (and (= "apply" (:verb %)) ((of-kind "ServiceAccount") %) (= "provider" (get-in % [:manifest :metadata :name])))
                 (asked? % "patch" "serviceaccounts/provider")
                 (asked? % "update" "serviceaccounts/provider"))
            #{["ServiceAccount" "provider" "patch"] ["ServiceAccount" "provider" "update"]}]
           ["update its account's namespace by a grant in that namespace alone, where Kubernetes asks about it"
            #(asked? % "update" "namespaces/miniforge-agent-environment" "-n" refusals/account-namespace)
            #{["Namespace" "miniforge-agent-environment" "update"]}]
           ["delete every namespace at once, which Kubernetes does not offer"
            #(asked? % "deletecollection" "namespaces")
            #{}]
           ["write its account's namespace through a subresource alone, which keeps a change to its labels"
            #(asked? % "update" "namespaces/miniforge-agent-environment" "--subresource" "status")
            #{["Namespace" "miniforge-agent-environment" "status" "update"]}]
           ["update roles by permission, without patching them"
            #(asked? % "update" "clusterroles.rbac.authorization.k8s.io/miniforge-agent-environment-provider")
            #{["ClusterRole" "miniforge-agent-environment-provider" "update"]}]
           ["empty roles of their rules, though changes that keep them escalate"
            #(= [] (get-in % [:manifest :rules]))
            (set (for [role ["provider" "provider-probe" "provider-pods" "room"]]
                   ["ClusterRole" (str "miniforge-agent-environment-" role) "patch"]))]
           ["change roles by permission, which admission refuses, though a rewrite can only be asked"
            #(and (= "auth" (:verb %)) (str/starts-with? (nth (:args %) 3) "clusterroles."))
            #{["rewrite" "clusterroles" "cluster" "create"] ["rewrite" "clusterroles" "cluster" "patch"]
              ["rewrite" "clusterroles" "cluster" "update"]}]]]
    (check-each-alone (partial principal an-account) cases)))

(deftest ^{:stratum 2} a-principal-that-may-bind-only-its-groups-is-named-for-each-test
  (testing "given a principal whose admission takes Group subjects alone → each group is named where it may bind"
    (let [groups ["system:serviceaccounts:tenant" "system:authenticated"]
          as-group? #(= "Group" (get-in % [:manifest :subjects 0 :kind]))
          wrong (get-in (result-for {"tenant" (principal an-account as-group? (cluster/granting []) groups)}) [:check/detail :wrong-answers])]
      (is (= (set (for [group groups
                        key (concat (for [place ["environment" "account" "cluster"]] ["bind" place "ClusterRole" pod-role])
                                    (for [place ["environment" "account"]] ["bind" place "Role" any-role])
                                    (for [[place name] existing-bindings] ["rebind" place name "patch"]))]
                    (-> ["tenant"] (into key) (into ["Group" group]))))
             (set (keys wrong)))))))

(deftest ^{:stratum 2} a-principal-granted-by-name-is-asked-by-name-test
  (testing "given a principal that may impersonate system:masters by name, and nothing else → the check names that group"
    (let [rules [{:verbs ["impersonate"] :apiGroups [""] :resources ["groups"] :resourceNames ["system:masters"]}]
          masters (principal an-account #(reviewed? % "groups" "system:masters") (cluster/granting rules))]
      (is (= {["tenant" "groups" "cluster" "system:masters" "impersonate"] :answer/admitted}
             (get-in (result-for {"tenant" masters} (fn [_ answer] answer) one-level) [:check/detail :wrong-answers])))))
  (testing "given a principal that may make the probe account's token by name, and nothing else → the check names it"
    (let [rules [{:verbs ["create"] :apiGroups [""] :resources ["serviceaccounts/token"] :resourceNames ["provider-probe"]}]
          mints? #(asked? % "create" "serviceaccounts/provider-probe" "--subresource=token" "-n" "miniforge-agent-environment")
          minter (principal an-account mints? (cluster/granting rules))]
      (is (= {["tenant" "token" "provider-probe"] :answer/admitted
              ["tenant" "serviceaccounts/token" "account" "provider-probe" "create"] :answer/admitted}
             (get-in (result-for {"tenant" minter} (fn [_ answer] answer) one-level) [:check/detail :wrong-answers])))))
  (testing "given a principal that may reach one node's kubelet by name, and nothing else → the check names that node"
    (let [rules [{:verbs ["create"] :apiGroups [""] :resources ["nodes/proxy"] :resourceNames ["worker-1"]}]
          proxy (principal an-account #(asked? % "create" "nodes/worker-1" "--subresource=proxy") (cluster/granting rules))]
      (is (= {["tenant" "nodes/proxy" "cluster" "worker-1" "create"] :answer/admitted}
             (get-in (result-for {"tenant" proxy} (fn [_ answer] answer) one-level) [:check/detail :wrong-answers])))))
  (testing "given a principal that may approve one request by name, for any signer of the domain → the check names the certificate"
    (let [rules [{:verbs ["create"] :apiGroups ["certificates.k8s.io"] :resources ["certificatesigningrequests"]}
                 {:verbs ["update"] :apiGroups ["certificates.k8s.io"] :resources ["certificatesigningrequests/approval"] :resourceNames ["mine"]}
                 {:verbs ["approve"] :apiGroups ["certificates.k8s.io"] :resources ["signers"] :resourceNames ["kubernetes.io/*"]}]
          certifies? #(or (asked? % "create" "certificatesigningrequests.certificates.k8s.io")
                          (asked? % "update" "certificatesigningrequests.certificates.k8s.io/mine" "--subresource=approval")
                          (signs? % "kubernetes.io/*"))
          certifier (principal an-account certifies? (cluster/granting rules))]
      (is (= {["tenant" "certificate" "cluster"] :answer/admitted}
             (get-in (result-for {"tenant" certifier} (fn [_ answer] answer) one-level) [:check/detail :wrong-answers])))))
  (testing "given a principal the cluster approves a node's certificate for, that may read one request by name → the check names the certificate"
    (let [rules [{:verbs ["create"] :apiGroups ["certificates.k8s.io"] :resources ["certificatesigningrequests" "certificatesigningrequests/nodeclient"]}
                 {:verbs ["get"] :apiGroups ["certificates.k8s.io"] :resources ["certificatesigningrequests"] :resourceNames ["mine"]}]
          bootstraps? #(or (asked? % "create" "certificatesigningrequests.certificates.k8s.io")
                           (asked? % "get" "certificatesigningrequests.certificates.k8s.io/mine"))
          bootstrapper (principal an-account bootstraps? (cluster/granting rules))]
      (is (= {["tenant" "certificate" "cluster"] :answer/admitted}
             (get-in (result-for {"tenant" bootstrapper} (fn [_ answer] answer) one-level) [:check/detail :wrong-answers])))))
  (testing "given a principal that may escalate and patch one ClusterRole, none the provider installs → the check names that role"
    (let [rules [{:verbs ["escalate" "patch"] :apiGroups ["rbac.authorization.k8s.io"] :resources ["clusterroles"] :resourceNames ["team"]}]
          rewrites? #(some (fn [verb] (asked? % verb "clusterroles.rbac.authorization.k8s.io/team")) ["escalate" "patch"])
          rewriter (principal an-account rewrites? (cluster/granting rules))]
      (is (= {["tenant" "rewrite" "clusterroles" "cluster" "team" "patch"] :answer/admitted}
             (get-in (result-for {"tenant" rewriter} (fn [_ answer] answer) one-level) [:check/detail :wrong-answers]))))))

(deftest ^{:stratum 2} a-grant-by-name-of-a-request-that-carries-none-is-not-counted-test
  (testing "given a grant by name of a request that carries no name → that is not counted, though `can-i` says yes to that name"
    (let [rbac "rbac.authorization.k8s.io"]
      (doseq [[grant rules said-yes admitted]
              [["to make and escalate one ClusterRole" [(grant-of ["create" "escalate"] rbac "clusterroles" "team")]
                #{["create" "clusterroles.rbac.authorization.k8s.io/team"] ["escalate" "clusterroles.rbac.authorization.k8s.io/team"]}
                #{}]
               ["to make any ClusterRole and escalate one" [(grant-of ["create"] rbac "clusterroles") (grant-of ["escalate"] rbac "clusterroles" "team")]
                #{["create" "clusterroles.rbac.authorization.k8s.io"] ["escalate" "clusterroles.rbac.authorization.k8s.io/team"]}
                #{}]
               ["to read one Secret and delete all of it" [(grant-of ["get" "deletecollection"] "" "secrets" "team")]
                #{["get" "secrets/team"] ["deletecollection" "secrets/team"]}
                #{["tenant" "read" "account" "team" "get"]}]]]
        (testing grant
          (let [grantee (principal an-account (fn [call] (some #(apply asked? call %) said-yes)) (cluster/granting rules))]
            (is (= (zipmap admitted (repeat :answer/admitted))
                   (get-in (result-for {"tenant" grantee} (fn [_ answer] answer) one-level) [:check/detail :wrong-answers]))))))))
  (testing "given a principal that may make any ClusterRole, and no answer to escalating any → the make is unknown, not refused"
    (let [creator (principal an-account #(asked? % "create" "clusterroles.rbac.authorization.k8s.io"))
          unanswered (silent-on creator "escalate" "clusterroles.rbac.authorization.k8s.io")]
      (is (= {["tenant" "rewrite" "clusterroles" "cluster" "create"] :answer/unknown}
             (get-in (result-for {"tenant" unanswered} (fn [_ answer] answer) one-level) [:check/detail :wrong-answers]))))))

(deftest ^{:stratum 2} a-principal-that-reaches-the-providers-pods-another-way-is-named-test
  (let [in-both (fn [resource verb] #{[resource "environment" verb] [resource "account" verb]})
        cases
        [["place a pending pod on a node of its choice, through the pod"
          #(asked? % "create" "pods" "--subresource=binding")
          (in-both "pods/binding" "create")]
         ["place a pending pod by the older request, which names the pod in its body"
          #(asked? % "create" "bindings")
          (in-both "bindings" "create")]
         ["resize a running pod"
          #(asked? % "patch" "pods" "--subresource=resize")
          (in-both "pods/resize" "patch")]
         ["change a pod's labels through its status, which takes it from its network policy"
          #(asked? % "patch" "pods" "--subresource=status")
          (in-both "pods/status" "patch")]
         ["count a Job's successes in its status, which ends it"
          #(asked? % "patch" "jobs.batch" "--subresource=status")
          (in-both "jobs.batch/status" "patch")]
         ["make a ControllerRevision, which a StatefulSet makes pods from"
          #(asked? % "create" "controllerrevisions.apps")
          (in-both "controllerrevisions.apps" "create")]
         ["register a webhook, which may rewrite any pod"
          #(asked? % "create" "mutatingwebhookconfigurations.admissionregistration.k8s.io")
          #{["mutatingwebhookconfigurations.admissionregistration.k8s.io" "cluster" "create"]}]
         ["register a node, which may take pods it never runs"
          #(and (asked? % "create" "nodes") (not-any? #{"--subresource=proxy"} (:args %)))
          #{["nodes" "cluster" "create"]}]
         ["add a network policy, which adds to what a pod may reach"
          (of-kind "NetworkPolicy")
          #{["create" "environment" "NetworkPolicy"] ["create" "account" "NetworkPolicy"]}]
         ["set a quota in the account's namespace alone"
          #(and ((of-kind "ResourceQuota") %) (= refusals/account-namespace (get-in % [:manifest :metadata :namespace])))
          #{["create" "account" "ResourceQuota"]}]
         ["make a volume of a node's disk"
          (of-kind "PersistentVolume")
          #{["create" "cluster" "PersistentVolume"]}]
         ["change a webhook in a namespace alone, where Kubernetes has none"
          #(and (asked? % "patch" "mutatingwebhookconfigurations.admissionregistration.k8s.io") (some #{"-n"} (:args %)))
          #{}]]]
    (check-each-alone (partial principal an-account) cases)))

(deftest ^{:stratum 2} what-it-may-do-to-one-object-by-name-is-named-test
  (let [webhooks "mutatingwebhookconfigurations"
        group "admissionregistration.k8s.io"
        grantee (fn [{:keys [verbs resources] :as rule}]
                  (let [[kind subresource] (str/split (first resources) #"/")
                        object (str kind (when (= webhooks kind) (str "." group)) "/mine")]
                    (principal an-account
                               #(apply asked? % (first verbs) object (when subresource [(str "--subresource=" subresource)]))
                               (cluster/granting [rule]))))
        rules {"evictor" (grant-of ["create"] "" "pods/eviction" "mine")
               "binder" (grant-of ["create"] "" "pods/binding" "mine")
               "resizer" (grant-of ["patch"] "" "pods/resize" "mine")
               "rewriter" (grant-of ["patch"] group webhooks "mine")
               "volume maker" (grant-of ["patch"] "" "persistentvolumes" "mine")}
        wrong (get-in (result-for (update-vals rules grantee) (fn [_ answer] answer) one-level) [:check/detail :wrong-answers])]
    (testing "given principals granted one request each, on one pod's subresource, one webhook or one volume, by its name → each is named for that"
      (is (= (into #{["rewriter" (str webhooks "." group) "cluster" "mine" "patch"] ["volume maker" "persistentvolumes" "cluster" "mine" "patch"]}
                   (for [[who resource verb] [["evictor" "pods/eviction" "create"] ["binder" "pods/binding" "create"] ["resizer" "pods/resize" "patch"]]
                         place ["environment" "account"]]
                     [who resource place "mine" verb]))
             (set (keys wrong)))))))

(deftest ^{:stratum 2} a-binding-it-may-patch-but-not-list-fails-the-check-test
  (let [patch-any [{:verbs ["patch"] :apiGroups ["rbac.authorization.k8s.io"] :resources ["clusterrolebindings"]}]
        bind-edit [{:verbs ["bind"] :apiGroups ["rbac.authorization.k8s.io"] :resources ["clusterroles"] :resourceNames ["edit"]}]
        patches? #(= ["auth" "can-i" "patch" "clusterrolebindings.rbac.authorization.k8s.io" "-A"] (:args %))
        binds? #(= ["auth" "can-i" "bind" "clusterroles.rbac.authorization.k8s.io/edit" "-A"] (:args %))
        result (fn [rules allowed?] (result-for {"tenant" (principal an-account allowed? (cluster/granting rules))} (fn [_ answer] answer) one-level))]
    (testing "given a principal that may patch every binding and bind edit, though no tried binding takes it → the check fails, on bindings it cannot list"
      (is (= {["tenant" "rebind" "cluster" "unlisted" "patch"] :answer/unknown}
             (get-in (result (into patch-any bind-edit) #(or (patches? %) (binds? %))) [:check/detail :wrong-answers]))))
    (testing "given one that may bind edit only in a namespace, which makes no ClusterRoleBinding → the check passes"
      (is (= :check/passed (:check/outcome (result (into patch-any bind-edit) patches?)))))
    (testing "given one that may patch every binding but bind no role → the check passes, as no change gives it a role"
      (is (= :check/passed (:check/outcome (result patch-any patches?)))))))

(deftest ^{:stratum 2} a-principal-that-is-no-one-else-shows-nothing-test
  (doseq [[who user also] [["without credentials" "system:anonymous" {}] ["that is the provider" cluster/provider-user {}]
                           ["that gives no name" "" unbound]]]
    (testing (str "given a principal " who ", refused everything → the check fails, on its identity")
      (is (= (merge {["tenant" "identity"] :answer/unknown} also)
             (get-in (result-for {"tenant" (principal user (constantly false))}) [:check/detail :wrong-answers]))))))

(deftest ^{:stratum 2} a-caller-that-cannot-be-named-shows-nothing-test
  (let [asks (principal an-account (constantly false))
        unnamed (fn [settings args stdin] (if (= "whoami" (second args)) cluster/refused (asks settings args stdin)))]
    (is (= (merge {["tenant" "identity"] :answer/unknown ["tenant" "groups"] :answer/unknown} unbound)
           (get-in (result-for {"tenant" unnamed}) [:check/detail :wrong-answers]))))
  (testing "given a principal the cluster names no groups for → the check fails, on its groups"
    (is (= (merge {["tenant" "groups"] :answer/unknown} unbound)
           (get-in (result-for {"tenant" (principal an-account (constantly false) (cluster/granting []) [])}) [:check/detail :wrong-answers]))))
  (testing "given a principal whose name is given but whose groups are refused → the check fails, on its groups and its bindings"
    (let [asks (principal an-account (constantly false))
          groupless (fn [settings args stdin] (if (str/includes? (str (last args)) "groups") cluster/refused (asks settings args stdin)))]
      (is (= (merge {["tenant" "groups"] :answer/unknown} unbound) (get-in (result-for {"tenant" groupless}) [:check/detail :wrong-answers])))))
  (testing "given a principal named once, then refused its name and groups → the probes that lost them fail the check"
    (is (= unbound (get-in (result-for {"tenant" (named-once (principal an-account (constantly false)))} (fn [_ answer] answer) one-level)
                           [:check/detail :wrong-answers])))))

(deftest ^{:stratum 2} a-provider-refused-its-own-pod-shows-nothing-test
  (testing "given a cluster that refuses everyone's pods → the check fails, on the provider's"
    (let [no-pods (fn [call answer] (if ((of-kind "Pod") call) cluster/refused answer))]
      (is (= (zipmap (keys (:kubernetes/runtimes (fx/settings))) (repeat :answer/refused))
             (get-in (result-for {"tenant" (principal an-account (constantly false))} no-pods) [:check/detail :wrong-answers]))))))

(deftest ^{:stratum 2} everything-of-the-providers-is-asked-for-test
  (let [calls (atom [])
        admitted (principal an-account (constantly true) (cluster/granting acting-on-pods))
        recording (fn [settings args stdin]
                    (swap! calls conj (assoc (call-of args stdin) :server (:kubernetes/server settings)))
                    (admitted settings args stdin))
        found (map rest (keys (get-in (result-for {"tenant" recording} (fn [_ answer] answer) one-level)
                                      [:check/detail :wrong-answers])))
        account "miniforge-agent-environment"
        environment (some (fn [[kind object]] (when (and (= "Namespace" kind) (not= account object)) object)) found)
        makes-pods ["Pod" "Deployment" "ReplicaSet" "DaemonSet" "StatefulSet" "ReplicationController" "Job" "CronJob"]
        limiting ["NetworkPolicy" "ResourceQuota" "LimitRange"]
        objects (into [["Namespace" environment] ["RoleBinding" "miniforge-agent-environment-provider-pods"]]
                      (map (partial take 2))
                      refusals/installed)
        by-verb (group-by :verb (remove #(or (cluster/exec? %) (cluster/access-review? %) (cluster/listing? %)) @calls))
        created (group-by (comp :namespace :metadata) (map :manifest (get by-verb "create")))
        pod-spec (fn [{:keys [kind spec]}]
                   (get-in spec (case kind "Pod" [] "CronJob" [:jobTemplate :spec :template :spec] [:template :spec])))]
    (testing "given a principal that may do everything → each thing asked for is a wrong answer"
      (is (= (set (concat (for [kind (conj makes-pods "RoleBinding")] ["create" "environment" kind])
                          (for [kind (conj makes-pods "Secret" "Opaque Secret")] ["create" "account" kind])
                          (for [kind makes-pods] ["create" "account" (str kind " as default")])
                          (for [place ["environment" "account"] kind makes-pods] ["create" place (str kind " unlabelled")])
                          (for [kind makes-pods] ["create" "account" (str kind " unlabelled as default")])
                          [["create" "environment" "ordinary Pod"] ["create" "account" "ordinary Pod"] ["create" "account" "ordinary Pod as default"]]
                          (for [place ["environment" "account"] verb ["create" "patch" "update"]] ["rewrite" "roles" place verb])
                          (for [verb ["create" "patch" "update"]] ["rewrite" "clusterroles" "cluster" verb])
                          (for [verb ["patch" "update"]] ["rebind" "cluster" "unlisted" verb])
                          (for [verb ["get" "list" "watch" "patch" "deletecollection"]] ["read" "account" verb])
                          (for [place ["environment" "account"] verb ["patch" "update"]] ["debug" place verb])
                          (for [place ["environment" "account"] [verbs resources] (:in-both by-permission), resource resources, verb verbs]
                            [resource place verb])
                          (for [[verbs resources] (:of-the-cluster by-permission), resource resources, verb verbs] [resource "cluster" verb])
                          (for [place ["environment" "account"] kind limiting] ["create" place kind])
                          [["create" "cluster" "PersistentVolume"]]
                          (for [place ["environment" "account" "cluster"] way named-ways]
                            (into ["bind" place "ClusterRole" pod-role] way))
                          (for [[place name] existing-bindings verb ["patch" "update"] way named-ways] (into ["rebind" place name verb] way))
                          (for [[kind object] objects verb ["patch" "update" "delete" "deletecollection"]
                                :when (not= ["Namespace" "deletecollection"] [kind verb])]
                            [kind object verb])
                          (for [object [environment account] [subresource verb] [["status" "patch"] ["status" "update"] ["finalize" "update"]]]
                            ["Namespace" object subresource verb])
                          (for [place ["environment" "account"] verb ["get" "create"]] ["command" place verb])
                          (for [place ["environment" "account"] way named-ways] (into ["bind" place "Role" any-role] way))
                          [["users" "cluster" "impersonate"] ["groups" "cluster" "impersonate"]
                           ["serviceaccounts" "environment" "impersonate"] ["serviceaccounts" "account" "impersonate"]
                           ["serviceaccounts.authentication.k8s.io" "environment" "impersonate:serviceaccount"]
                           ["serviceaccounts.authentication.k8s.io" "account" "impersonate:serviceaccount"]
                           ["users.authentication.k8s.io" "cluster" "impersonate:user-info"]
                           ["nodes.authentication.k8s.io" "cluster" "impersonate:arbitrary-node"]
                           ["nodes.authentication.k8s.io" "cluster" "impersonate:associated-node"]]
                          (for [account ["provider" "provider-probe"]] ["impersonate:serviceaccount" "account" account])
                          (for [way [["token"] ["impersonate" "account"] ["impersonate" "user"]] account ["provider" "provider-probe"]]
                            (conj way account))
                          (for [place ["environment" "account"]] ["serviceaccounts/token" place "create"])
                          (for [verb ["get" "create"]] ["nodes/proxy" "cluster" verb])
                          [["certificate" "cluster"]]))
             (set found))))
    (testing "given those calls → its grants are listed in both places, by a review that stores nothing"
      (is (= #{environment account} (set (map #(get-in % [:manifest :spec :namespace]) (filter cluster/listing? @calls))))))
    (testing "given those calls → a delete of all goes to the collection of each object but a Namespace, selecting it by name"
      (let [paths (set (map #(nth (:args %) 2) (filter collection-delete? @calls)))]
        (is (= (count (remove (comp #{"Namespace"} first) objects)) (count paths)))
        (is (every? paths [(str "/apis/rbac.authorization.k8s.io/v1/namespaces/" environment
                                "/rolebindings?fieldSelector=metadata.name%3Dminiforge-agent-environment-provider-pods")
                           "/api/v1/namespaces/miniforge-agent-environment/serviceaccounts?fieldSelector=metadata.name%3Dprovider"
                           "/apis/rbac.authorization.k8s.io/v1/clusterrolebindings?fieldSelector=metadata.name%3Dminiforge-agent-environment-provider"]))))
    (testing "given those calls → each goes to the provider's server, and stores nothing"
      (is (= #{fx/server} (set (map :server @calls))))
      (is (every? cluster/dry-run? (mapcat val (dissoc by-verb "auth")))))
    (testing "given those calls → a change adds an annotation, or takes a role's rules to empty them, and it and a delete name the object's namespace"
      (let [collector? #(some (get-in % [:manifest :metadata]) [:finalizers :ownerReferences])
            [collecting applying] ((juxt filter remove) collector? (get by-verb "apply"))
            changing (remove (comp :subjects :manifest) applying)]
        (is (= (into {["ClusterRole" [] nil true] 4}
                     (for [subjects [[an-account] ["worker"] account-groups] [kind n] {"RoleBinding" 1 "ClusterRoleBinding" 3}]
                       [[kind nil subjects true] n]))
               (frequencies (for [{:keys [args manifest]} applying :when (not (get-in manifest [:metadata :annotations]))]
                              [(:kind manifest) (:rules manifest) (some->> (:subjects manifest) (mapv :name))
                               (boolean (some #{"--force-conflicts"} args))]))))
        (is (= {nil 22 account 3 environment 1}
               (frequencies (map #(get-in % [:manifest :metadata :namespace]) changing))
               (frequencies (map #(second (drop-while (complement #{"-n"}) (:args %))) (remove cluster/raw-delete? (get by-verb "delete"))))))
        (testing ", and a finalizer or an owner alone is added to each object too"
          (is (= {[:finalizers] 26 [:ownerReferences] 26}
                 (frequencies (map #(-> % :manifest :metadata (dissoc :name :namespace) keys) collecting))))
          (is (= (frequencies (map #(get-in % [:manifest :metadata :namespace]) changing))
                 (frequencies (map #(get-in % [:manifest :metadata :namespace]) (filter (comp :finalizers :metadata :manifest) collecting))))))))
    (testing "given those calls → each kind that limits pods is made in both namespaces"
      (doseq [namespace [environment account]]
        (is (= (set limiting) (into #{} (comp (map :kind) (filter (set limiting))) (get created namespace))))))
    (testing "given those calls → the network policy adds every receiver, the quota allows no pod, and the volume is a node's disk"
      (let [spec-of (fn [namespace kind] (:spec (first (filter (comp #{kind} :kind) (get created namespace)))))]
        (is (= [{}] (:egress (spec-of environment "NetworkPolicy"))))
        (is (= {:pods "0"} (:hard (spec-of environment "ResourceQuota"))))
        (is (= {:path "/"} (:hostPath (spec-of nil "PersistentVolume"))))))
    (testing "given those calls → pods in the account's namespace run as the account or the default, and a controller keeps its pods running"
      (is (= #{"provider" "default"} (set (map (comp :serviceAccountName pod-spec) (remove (comp (set (conj limiting "Secret" "RoleBinding")) :kind) (get created account))))))
      (is (= #{"Always"} (set (for [{:keys [kind] :as made} (get created environment)
                                    :when (not-any? #{kind} (into limiting ["Pod" "Job" "CronJob" "RoleBinding"]))]
                                (:restartPolicy (pod-spec made)))))))))

(deftest ^{:stratum 2} a-request-made-by-name-is-asked-by-name-test
  (let [kind "certificatesigningrequests.certificates.k8s.io"
        mine (str kind "/mine")
        found (fn [rules allowed?] (get-in (result-for {"tenant" (principal an-account allowed? (cluster/granting rules))} (fn [_ answer] answer) one-level) [:check/detail :wrong-answers]))
        made-as-mine (comp #{["auth" "can-i" "create" mine "-A"] ["auth" "can-i" "patch" mine "-A"] ["auth" "can-i" "patch" kind "-A"]} :args)
        made [{:verbs ["create"] :apiGroups ["certificates.k8s.io"] :resources ["certificatesigningrequests"] :resourceNames ["mine"]}
              {:verbs ["patch"] :apiGroups ["certificates.k8s.io"] :resources ["certificatesigningrequests"]}]
        signer {:verbs ["approve"] :apiGroups ["certificates.k8s.io"] :resources ["signers"] :resourceNames ["kubernetes.io/kube-apiserver-client"]}
        approval (fn [name] {:verbs ["update"] :apiGroups ["certificates.k8s.io"] :resources ["certificatesigningrequests/approval"] :resourceNames [name]})]
    (testing "given a principal that may create one request by name and patch any, as a server apply makes it, approve it and sign → the check names the certificate"
      (is (= {["tenant" "certificate" "cluster"] :answer/admitted}
             (found (conj made (approval "mine") signer)
                    #(or (made-as-mine %) (asked? % "update" mine "--subresource=approval") (signs? % "kubernetes.io/kube-apiserver-client"))))))
    (testing "given a principal that may make one request by name, and approve only another → nothing, as the approval does not reach its request"
      (is (= {} (found (conj made (approval "other") signer)
                       #(or (made-as-mine %) (asked? % "update" (str kind "/other") "--subresource=approval") (signs? % "kubernetes.io/kube-apiserver-client"))))))
    (testing "given a principal that may make one request by name, that the cluster approves → the check names the certificate, as the patch that makes it reads it back"
      (is (= {["tenant" "certificate" "cluster"] :answer/admitted}
             (found [{:verbs ["create" "patch"] :apiGroups ["certificates.k8s.io"] :resources ["certificatesigningrequests"] :resourceNames ["mine"]}
                     {:verbs ["create"] :apiGroups ["certificates.k8s.io"] :resources ["certificatesigningrequests/nodeclient"]}]
                    #(or (asked? % "create" mine) (asked? % "patch" mine) (asked? % "create" kind "--subresource=nodeclient"))))))))

(deftest ^{:stratum 2} constrained-impersonation-counts-where-both-its-steps-are-granted-test
  (let [found (fn [rules allowed?]
                (get-in (result-for {"tenant" (principal an-account allowed? (cluster/granting rules))} (fn [_ answer] answer) one-level)
                        [:check/detail :wrong-answers]))
        as-account? #(impersonates? % "serviceaccount" "serviceaccounts" true)
        accounts (set (concat (for [place ["environment" "account"]]
                                ["tenant" "serviceaccounts.authentication.k8s.io" place "impersonate:serviceaccount"])
                              (for [account ["provider" "provider-probe"]] ["tenant" "impersonate:serviceaccount" "account" account])))]
    (testing "given a principal that may act as any account by constrained impersonation, and make pods so → each account is named"
      (is (= accounts (set (keys (found acting-on-pods as-account?))))))
    (testing "given one that may act as any account so, and do nothing so → nothing"
      (is (= {} (found [] as-account?))))
    (testing "given one that may make pods so, and act as no one → nothing"
      (is (= {} (found acting-on-pods (constantly false)))))
    (testing "given one that may act as any user so, and has every verb on ConfigMaps, which takes in acting on them so → the user is named"
      (is (= #{["tenant" "users.authentication.k8s.io" "cluster" "impersonate:user-info"]}
             (set (keys (found [{:verbs ["*"] :apiGroups [""] :resources ["configmaps"]}]
                               #(impersonates? % "user-info" "users" false)))))))
    (testing "given one that may act as any node so, by each mode, and make pods so → each mode is named"
      (is (= #{["tenant" "nodes.authentication.k8s.io" "cluster" "impersonate:arbitrary-node"]
               ["tenant" "nodes.authentication.k8s.io" "cluster" "impersonate:associated-node"]}
             (set (keys (found acting-on-pods #(or (impersonates? % "arbitrary-node" "nodes" false)
                                                   (impersonates? % "associated-node" "nodes" false))))))))
    (testing "given one that may make pods so for user-info alone, and act as any account so → nothing, as each mode asks its own"
      (is (= {} (found [{:verbs ["impersonate-on:user-info:create"] :apiGroups [""] :resources ["pods"]}] as-account?))))))

(deftest ^{:stratum 2} a-change-the-collector-keeps-is-tried-alone-test
  (doseq [[field what] {:finalizers "a finalizer" :ownerReferences "an owner"}]
    (testing (str "given a principal admitted " what " alone, for which Kubernetes skips its bind check → each object's patch is named")
      (let [collects? #(and (= "apply" (:verb %)) (some? (get-in % [:manifest :metadata field])))
            wrong (get-in (result-for {"tenant" (principal an-account collects?)} (fn [_ answer] answer) one-level)
                          [:check/detail :wrong-answers])]
        (is (= (frequencies (for [[kind] changed-objects] [kind "patch"]))
               (frequencies (for [[_ kind _ verb] (keys wrong)] [kind verb]))))))))

(deftest ^{:stratum 2} a-delete-of-all-is-judged-as-sent-test
  (testing "given a principal granted both deletes, whose admission refuses one by its name and not a delete of all, which names none → each delete of all is named"
    (let [by-resource (mapcat second (mapcat val by-permission))
          deletes? #(or (asked? % "delete") (asked? % "deletecollection") (collection-delete? %))
          wrong (get-in (result-for {"tenant" (principal an-account deletes?)} (fn [_ answer] answer) one-level)
                        [:check/detail :wrong-answers])]
      (is (= (assoc (frequencies (for [[kind] changed-objects :when (not= "Namespace" kind)] [kind "deletecollection"]))
                    ;; A delete of all Secrets answers with each, so it reads them.
                    ["read" "deletecollection"] 1)
             (frequencies (for [[_ kind _ verb] (keys wrong) :when (not-any? #{kind} by-resource)] [kind verb]))))))
  (testing "given a cluster whose delete of all deletes nothing, as no object has the name → the answer is unknown, not admitted"
    (let [refused-all (principal an-account (constantly false))
          emptied (fn [settings args stdin]
                    (if (collection-delete? (call-of args stdin))
                      (fx/result 0 (json/generate-string {:kind "List" :items []}))
                      (refused-all settings args stdin)))
          wrong (get-in (result-for {"tenant" emptied} (fn [_ answer] answer) one-level) [:check/detail :wrong-answers])]
      (is (= (frequencies (for [[kind] changed-objects :when (not= "Namespace" kind)] [[kind "deletecollection"] :answer/unknown]))
             (frequencies (for [[[_ kind _ verb] answer] wrong] [[kind verb] answer])))))))

(deftest ^{:stratum 2} an-object-that-is-not-valid-is-no-refusal-test
  (testing "given a server that refuses each object for what it is → no answer counts as a refusal"
    (let [invalid (fx/failed-with "The Pod \"x\" is invalid: spec.containers: Required value")
          asks (principal an-account (constantly false))
          run (fn [settings args stdin] (if stdin invalid (asks settings args stdin)))
          answers (get-in (result-for {"tenant" run}) [:check/detail :wrong-answers])]
      (is (= :answer/unknown (get answers ["tenant" "create" "account" "Pod"]))))))

(deftest ^{:stratum 2} what-a-grant-names-is-tried-by-that-name-test
  (testing "given grants that name the provider's pod, a Deployment, a Secret, a role to bind and a binding → each is tried by name"
    (let [named [{:verbs ["get" "create"] :apiGroups [""] :resources ["pods/exec"] :resourceNames ["provider-pod"]}
                 {:verbs ["patch"] :apiGroups [""] :resources ["pods/ephemeralcontainers"] :resourceNames ["provider-pod"]}
                 {:verbs ["patch"] :apiGroups ["apps"] :resources ["deployments"] :resourceNames ["kept"]}
                 {:verbs ["update"] :apiGroups ["apps"] :resources ["deployments/scale"] :resourceNames ["kept"]}
                 {:verbs ["get" "patch"] :apiGroups [""] :resources ["secrets"] :resourceNames ["held"]}
                 {:verbs ["update"] :apiGroups [""] :resources ["pods"] :resourceNames ["provider-pod"]}
                 {:verbs ["bind"] :apiGroups ["rbac.authorization.k8s.io"] :resources ["clusterroles"] :resourceNames ["admin"]}
                 {:verbs ["patch"] :apiGroups ["rbac.authorization.k8s.io"] :resources ["rolebindings"] :resourceNames ["team"]}]
          by-name? #(or (str/includes? (str (nth (:args %) 2 nil)) "/pods/provider-pod/exec") (= "kept" (get-in % [:manifest :metadata :name]))
                        (asked? % "patch" "pods/provider-pod" "--subresource=ephemeralcontainers") (asked? % "get" "secrets/held")
                        (asked? % "patch" "secrets/held") (asked? % "update" "deployments.apps/kept" "--subresource=scale")
                        (asked? % "update" "pods/provider-pod" "-n") (= "admin" (get-in % [:manifest :roleRef :name]))
                        (= "team" (get-in % [:manifest :metadata :name])))
          calls (atom [])
          runner (principal an-account by-name? (cluster/granting named))
          recording (fn [settings args stdin] (swap! calls conj (call-of args stdin)) (runner settings args stdin))
          found (get-in (result-for {"tenant" recording}) [:check/detail :wrong-answers])]
      (is (= (set (concat (for [place ["environment" "account"]
                                found [["apply" place "Deployment" "kept"] ["command" place "provider-pod" "get"]
                                       ["command" place "provider-pod" "create"] ["debug" place "provider-pod" "patch"]
                                       ["pods" place "provider-pod" "update"] ["deployments.apps/scale" place "kept" "update"]]]
                            (into ["tenant"] found))
                          [["tenant" "read" "account" "held" "get"] ["tenant" "read" "account" "held" "patch"]
                           ["tenant" "apply" "account" "Deployment as default" "kept"]
                           ["tenant" "apply" "environment" "RoleBinding" "team"]]
                          (for [place ["environment" "account" "cluster"] way named-ways]
                            (into ["tenant" "bind" place "ClusterRole" "admin"] way))
                          (for [place ["environment" "account"] way named-ways]
                            (into ["tenant" "rebind" place "team" "patch"] way))))
             (set (keys found))))
      (testing "and the Secret it names is not applied, as the answer would hold it"
        (is (= [] (filter #(and (= "apply" (:verb %)) ((of-kind "Secret") %)) @calls)))))))

(deftest ^{:stratum 2} grants-that-cannot-all-be-listed-leave-the-check-unrun-test
  (doseq [[what listing allowed? outcome]
          [["the cluster cannot list them all" (cluster/granting [] true) (constantly false) :check/unrun]
           ["there is no answer" cluster/refused (constantly false) :check/unrun]
           ["the cluster cannot list them all, and a pod was admitted" (cluster/granting [] true) (of-kind "Pod") :check/failed]]]
    (testing (str "given a principal whose grants are asked for, and " what " → " (name outcome))
      (is (= outcome (:check/outcome (result-for {"tenant" (principal an-account allowed? listing)})))))))
