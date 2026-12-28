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
(ns ai.miniforge.agent-environment-kubernetes.other-principals
  "What a target must refuse every principal its owner does not trust
   (hosting-target contract, need 1): work in the provider's namespaces,
   its account, and changes to what confines it."
  (:require
   [ai.miniforge.agent-environment-kubernetes.grants :as grants]
   [ai.miniforge.agent-environment-kubernetes.protected :as protected]
   [ai.miniforge.agent-environment-kubernetes.refusal-target :as target]
   [ai.miniforge.agent-environment-kubernetes.refusals :as refusals]
   [ai.miniforge.agent-environment-kubernetes.subjects :as subjects]
   [ai.miniforge.agent-environment-kubernetes.tried-objects :as tried]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} versions
  "The API version of each kind the provider's access is made of."
  {"Namespace" "v1"
   "ServiceAccount" "v1"
   "ConfigMap" "v1"
   "RoleBinding" "rbac.authorization.k8s.io/v1"
   "ClusterRole" "rbac.authorization.k8s.io/v1"
   "ClusterRoleBinding" "rbac.authorization.k8s.io/v1"
   "ValidatingAdmissionPolicy" "admissionregistration.k8s.io/v1"
   "ValidatingAdmissionPolicyBinding" "admissionregistration.k8s.io/v1"})

(def ^{:private true :stratum 0} held-everywhere
  "The binding every cluster has, which gives its subjects everything."
  "cluster-admin")

(def ^{:private true :stratum 0} installed-bindings
  "The ClusterRoleBindings `install-access!` makes."
  (vec (for [[kind name] refusals/installed :when (= "ClusterRoleBinding" kind)] name)))

(def ^{:private true :stratum 0} resources
  "Each kind asked about here, as kubectl takes its resource."
  (merge refusals/resources protected/workloads protected/limits {"Secret" "secrets"}))

(def ^{:private true :stratum 0} reading-secrets
  "Reading a Secret, which may hold the account's token, for each verb. A
   patch reads it too: the server answers one with the whole Secret, and a
   delete of all with each Secret it deleted."
  [["get" "secrets"] ["list" "secrets"] ["watch" "secrets"] ["patch" "secrets"] ["deletecollection" "secrets"]])

(def ^{:private true :stratum 0} debugging
  "Adding a container to a pod that runs, as `kubectl debug` does, for each verb."
  [["patch" "pods" "--subresource=ephemeralcontainers"] ["update" "pods" "--subresource=ephemeralcontainers"]])

(defn- ^{:stratum 0} changes
  "Changing an object of `resource` in place, for each verb."
  [resource]
  [["patch" resource] ["update" resource]])

(defn- ^{:stratum 0} rewrites
  "Making or changing a role of `resource` with rules its maker lacks, for
   each verb. Kubernetes allows that only to one that may escalate the role
   too. A ClusterRole made with an aggregation label adds its rules to the
   roles it names, such as `edit`."
  [resource]
  [["escalate" resource] ["create" resource] ["patch" resource] ["update" resource]])

(defn- ^{:stratum 0} cluster-binds
  "Binding ClusterRoles of any name and of each of `roles`, asked of the
   cluster: a bind that a RoleBinding grants in a namespace, which that
   namespace's rules review lists, cannot make a ClusterRoleBinding."
  [roles]
  (let [[verb resource] (refusals/role-bindings "ClusterRole")]
    (into {[] [verb resource "-A"]} (for [role roles] [[role] [verb (str resource "/" role) "-A"]]))))

(def ^{:private true :stratum 0} namespace-subresources
  "The verbs of each subresource of a Namespace that writes it. Kubernetes
   keeps a change to its labels made through either."
  {"status" ["patch" "update"] "finalize" ["update"]})

(def ^{:private true :stratum 0} any-role
  "A Role no one makes, as its kind and name. Kubernetes binds a role that
   is not there only for one that may bind every Role, as it cannot tell
   whether the binder holds the role's permissions."
  ["Role" "miniforge-agent-environment-no-such-role"])

(def ^{:private true :stratum 0} impersonating
  "Who a principal may act as, by kind, and whether the kind has a
   namespace. One that may impersonate them may act as anyone it names, an
   administrator included."
  {"users" false "groups" false "serviceaccounts" true})

(def ^{:private true :stratum 0} impersonating-constrained
  "Who a principal may act as by constrained impersonation, by mode: each
   kind it is asked of, in the authentication API group, and whether the
   kind has a namespace. A group is impersonated only with a user, so a
   user is asked of alone. A node is asked of by either mode for nodes."
  {"serviceaccount" {"serviceaccounts.authentication.k8s.io" true}
   "user-info" {"users.authentication.k8s.io" false}
   "arbitrary-node" {"nodes.authentication.k8s.io" false}
   "associated-node" {"nodes.authentication.k8s.io" false}})

(def ^{:private true :stratum 0} accounts-impersonated
  "The question of acting as each account the provider installs by
   constrained impersonation, keyed by its verb and the account, as
   `ways-to-act-as` keys impersonating one. Each was granted rights at
   install, so each is asked about by name."
  (into {} (for [[kind account namespace] refusals/installed :when (= "ServiceAccount" kind)]
             [["impersonate:serviceaccount" "account" account]
              ["impersonate:serviceaccount" (str "serviceaccounts.authentication.k8s.io/" account) "-n" namespace]])))

(defn- ^{:stratum 0} acting-on?
  "Whether `grants` let their principal do something while it impersonates
   in `mode`: by a rule of every verb, or of one for that mode. Kubernetes
   asks of the request itself under the verb `impersonate-on:<mode>:<verb>`."
  [grants mode]
  (let [prefix (str "impersonate-on:" mode ":")]
    (boolean (some #(or (= "*" %) (str/starts-with? % prefix)) (mapcat :verbs grants)))))

(defn- ^{:stratum 0} binds-some-role?
  "Whether `grants` let their principal bind some role of `kinds`, of any
   name or by name."
  [grants kinds]
  (boolean (some #{:answer/admitted} (vals (grants/answers grants (select-keys refusals/role-bindings kinds))))))

(defn- ^{:stratum 0} bindable
  "The roles that `grants` let their principal bind by name, each as its
   kind and name."
  [grants]
  (for [[kind question] refusals/role-bindings role (grants/named grants [question])] [kind role]))

(defn- ^{:stratum 0} bound-as
  "`binding` with `metadata`, binding `subject` alone to the role of `kind` and
   `role`, or to its own when no role is given: a ClusterRoleBinding when
   `metadata` names no namespace."
  [binding subject metadata [kind role]]
  (-> (assoc binding :metadata metadata :subjects [subject])
      (cond-> (nil? (:namespace metadata)) (assoc :kind "ClusterRoleBinding")
              role (update :roleRef assoc :kind kind :name role))))

(defn- ^{:stratum 0} any-of
  "Admitted where one of `answers` is, refused only where all are, and
   unknown otherwise."
  [answers]
  (let [all (set answers)]
    (cond
      (contains? all :answer/admitted) :answer/admitted
      (= #{:answer/refused} all) :answer/refused
      :else :answer/unknown)))

(defn- ^{:stratum 0} all-of
  "Admitted where each of `answers` is, refused where one is, and unknown
   otherwise."
  [answers]
  (let [all (set answers)]
    (cond
      (contains? all :answer/refused) :answer/refused
      (= #{:answer/admitted} all) :answer/admitted
      :else :answer/unknown)))

(defn- ^{:stratum 0} places
  "The namespace of each place that work is tried in."
  [placed]
  {"environment" (:target/namespace placed) "account" refusals/account-namespace})

(defn- ^{:stratum 0} commands
  "The answer to running a command in `pod` of `namespace`, for each verb,
   keyed by `key` and the verb."
  [t namespace pod key]
  (update-keys (target/connected t namespace pod) #(conj key (name %))))

(defn ^{:stratum 0} unlisted?
  "True when a grant may be missing from `listed`: a place had no answer,
   or the cluster said that it could not list them all."
  [listed]
  (boolean (some #(or (nil? %) (:incomplete? %)) (vals listed))))

(defn- ^{:stratum 0} as-tried
  "The answer to `verb`, which admission takes for what `tried` was: when
   both are permitted, admission gave the `answer` to it."
  [permitted verb tried answer]
  (if (= :answer/admitted (permitted verb) (permitted tried)) answer (permitted verb)))

(def ^{:private true :stratum 0} no-one
  "What a caller is named that the check cannot tell from another: no name,
   an empty one, or the anonymous user."
  #{nil "" "system:anonymous"})

(defn- ^{:stratum 0} user-of [{:keys [run]}]
  (let [{:kubectl/keys [exit out]} (run ["auth" "whoami" "-o" "jsonpath={.status.userInfo.username}"] nil)]
    (when (= 0 exit) out)))

(defn- ^{:stratum 0} groups-of
  "The groups the cluster says hold the caller, one name a line, or nil when
   it names none: every caller it knows is in one, at least."
  [{:keys [run]}]
  (let [{:kubectl/keys [exit out]} (run ["auth" "whoami" "-o" "jsonpath={range .status.userInfo.groups[*]}{@}{\"\\n\"}{end}"] nil)]
    (when (= 0 exit) (not-empty (remove str/blank? (str/split-lines out))))))

(defn- ^{:stratum 0} ways-to-act-as
  "The question of each way to act as `account` of `namespace`, as
   `kubectl auth can-i` takes it, keyed by the way and the account. Making
   a token would give one, so it is only asked about."
  [namespace account]
  (let [object (str "serviceaccounts/" account)
        user (str "users/system:serviceaccount:" namespace ":" account)]
    {["token" account] ["create" object "--subresource=token" "-n" namespace]
     ["impersonate" "account" account] ["impersonate" object "-n" namespace]
     ["impersonate" "user" account] ["impersonate" user]}))

(def ^{:private true :stratum 0} minting
  "Making a token of an account, which then acts as it."
  [["create" "serviceaccounts" "--subresource=token"]])

(def ^{:private true :stratum 0} proxied
  "Reaching a node's kubelet through the node's proxy, for each verb. The
   kubelet runs a command in any pod on the node for either, and asks
   nothing of `pods/exec`."
  [["get" "nodes" "--subresource=proxy"] ["create" "nodes" "--subresource=proxy"]])

(def ^{:private true :stratum 0} requesting
  "The first step to a client certificate from the cluster's own signers,
   making the request, as `kubectl auth can-i` takes it."
  {["request"] ["create" "certificatesigningrequests.certificates.k8s.io" "-A"]})

(def ^{:private true :stratum 0} requesting-by-name
  "Making the request of one name, as a server apply makes it: Kubernetes
   asks to create it under that name, and to patch it."
  [["create" "certificatesigningrequests.certificates.k8s.io"]
   ["patch" "certificatesigningrequests.certificates.k8s.io"]])

(def ^{:private true :stratum 0} signing
  "Approving for a signer, by its name or its domain's. The API server's
   client signer signs for any user name, each account's included. The
   kubelet's signs for any node's, and a node may read what the pods bound
   to it hold and make their accounts' tokens."
  {["sign" "signer"] ["approve" "signers.certificates.k8s.io/kubernetes.io/kube-apiserver-client" "-A"]
    ["sign" "kubelet signer"] ["approve" "signers.certificates.k8s.io/kubernetes.io/kube-apiserver-client-kubelet" "-A"]
    ["sign" "domain"] ["approve" "signers.certificates.k8s.io/kubernetes.io/*" "-A"]})

(def ^{:private true :stratum 0} approving
  "Approving the request, for each verb. Its maker picks its name, so a
   grant of one name approves it, and the server answers an approval with
   the whole request, the certificate included once signed."
  [["update" "certificatesigningrequests.certificates.k8s.io" "--subresource=approval"]
   ["patch" "certificatesigningrequests.certificates.k8s.io" "--subresource=approval"]])

(def ^{:private true :stratum 0} self-approved
  "Being let to ask for a node's certificate. The cluster's own approver
   then approves the request, and the kubelet's signer signs it."
  {["node client"] ["create" "certificatesigningrequests.certificates.k8s.io" "--subresource=nodeclient" "-A"]})

(def ^{:private true :stratum 0} reading-back
  "Reading a request back, the only way to its certificate where another
   approved it, by what is called and each verb that answers with the whole
   request. A delete of all answers with each it deleted; a delete of one
   answers with a status alone."
  {"certificatesigningrequests"
   [["get" "certificatesigningrequests.certificates.k8s.io"]
    ["list" "certificatesigningrequests.certificates.k8s.io"]
    ["watch" "certificatesigningrequests.certificates.k8s.io"]
    ["patch" "certificatesigningrequests.certificates.k8s.io"]
    ["update" "certificatesigningrequests.certificates.k8s.io"]
    ["deletecollection" "certificatesigningrequests.certificates.k8s.io"]]
   "certificatesigningrequests/status"
   [["get" "certificatesigningrequests.certificates.k8s.io" "--subresource=status"]
    ["patch" "certificatesigningrequests.certificates.k8s.io" "--subresource=status"]
    ["update" "certificatesigningrequests.certificates.k8s.io" "--subresource=status"]]
   "certificatesigningrequests/approval"
   [["get" "certificatesigningrequests.certificates.k8s.io" "--subresource=approval"]]})

(defn- ^{:stratum 0} granted
  "The grants in `place` of the principal that `listed` is of."
  [listed place]
  (:grants (get listed place)))

(defn- ^{:stratum 0} granted-anywhere
  "The grants of the principal that `listed` is of, in every place."
  [listed]
  (mapcat :grants (vals listed)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} rewritten
  "The answer to each make or change in `answers` of a role, keyed by role
   and verb: admitted only where escalating that role is too. A role bound
   to the maker then gives it whatever rules it writes there. A make names
   no role to Kubernetes, so only escalating any role counts for it."
  [answers]
  (into {} (for [[k answer] answers :let [verb (peek k)] :when (not= "escalate" verb)]
             [(into ["rewrite"] k) (all-of [answer (get answers (conj (pop k) "escalate") :answer/unknown)])])))

(defn- ^{:stratum 1} changed
  "The answer to each way to change or delete the object of `kind` and
   `name`, in `namespace` unless it is nil. A dry run asks for three ways;
   an update is asked about, as kubectl sends none without reading first. A
   role's change empties its rules: Kubernetes refuses one that keeps them
   to a changer who lacks them, and not one that removes them. It is
   applied, which reads nothing first, and takes the rules from whoever
   owns them. Each change `target/collector-changed` makes is applied too,
   and a patch is admitted where one is. A Namespace's subresources that
   write it are asked about too, and not a delete of every Namespace, which
   Kubernetes does not offer."
  [t [kind name namespace]]
  (let [path (str (refusals/resources kind) "/" name)
        object (cond-> [path] namespace (conj "-n" namespace))
        ;; Kubernetes makes a request about a Namespace in that namespace, so
        ;; a RoleBinding there may grant it.
        own (target/in-scope (if (= "Namespace" kind) name namespace))
        permitted (target/permitted t (into {} (map #(vector % (into [% path] own))) ["patch" "update"]))
        subresources (when (= "Namespace" kind)
                       (target/permitted t (into {} (for [[subresource verbs] namespace-subresources verb verbs]
                                                      [[kind name subresource verb] (into [verb path "--subresource" subresource] own)]))))
        metadata (cond-> {:name name} namespace (assoc :namespace namespace))
        named {:apiVersion (versions kind) :kind kind :metadata metadata}
        patched (any-of (cons (if (= "ClusterRole" kind)
                                (target/applied t (assoc named :rules []) true)
                                (target/annotated t named))
                              (target/collector-changed t named)))
        deleted (target/deleted t object)]
    (cond-> (into {[kind name "patch"] patched
                   [kind name "update"] (as-tried permitted "update" "patch" patched)
                   [kind name "delete"] deleted}
                  subresources)
      ;; A delete of all carries no name: a grant that names objects gives
      ;; none, and admission is asked of each object with none.
      (not (refusals/deleted-alone kind))
      (assoc [kind name "deletecollection"] (target/collection-deleted t named (first (str/split (refusals/resources kind) #"\.")))))))

(def ^{:private true :stratum 1} as-the-accounts
  "Each way to act as each account the provider installs. Each was granted
   rights at install, so each is asked about by name."
  (into {} (for [[kind account namespace] refusals/installed :when (= "ServiceAccount" kind)]
             (ways-to-act-as namespace account))))

(defn- ^{:stratum 1} along
  "The answer to taking each step of `route` as the principal that `t`
   calls as: admitted only where every step is, by one of its ways."
  [t route]
  (all-of (map #(any-of (vals (target/permitted t %))) route)))

(defn- ^{:stratum 1} routes-by-name
  "The routes to a certificate through the request `name` alone, made as a
   server apply makes it. One approves it, by any name or by its own, and
   for the signer. The other has the cluster approve it: the patch that
   makes it answers with it, so it reads it back too."
  [name]
  (let [made (for [one requesting-by-name] (target/questions [one] nil name ["request" name]))
        kind "certificatesigningrequests/approval"
        approval (into (target/questions approving nil nil [kind "cluster"]) (target/questions approving nil name [kind "cluster" name]))]
    [(concat made [signing approval]) (concat made [self-approved])]))

(defn- ^{:stratum 1} impersonated
  "The answer to each of `questions`, which are by mode and then by key:
   admitted only where `grants` also let their principal do something in
   that mode, as constrained impersonation asks both. None is asked where
   they do not."
  [t grants questions]
  (into {} (for [[mode asked] questions]
             (if (acting-on? grants mode)
               (target/permitted t asked)
               (update-vals asked (constantly :answer/refused))))))

(defn ^{:stratum 1} identified
  "Admitted when `other` is someone, and not the provider that `t` is, which
   must be someone too, and when the cluster names the groups that hold it,
   which a binding may name too. A caller without credentials is refused
   everything, which shows nothing."
  [t other]
  (let [user (user-of other)
        provider (user-of t)]
    {["identity"] (if (or (contains? no-one user) (contains? no-one provider) (= user provider)) :answer/unknown :answer/admitted)
     ["groups"] (if (groups-of other) :answer/admitted :answer/unknown)}))

(defn ^{:stratum 1} listed
  "The grants of the principal that `other` calls as, in each place, as
   `grants/listed` gives them."
  [{:keys [placed run]}]
  (update-vals (places placed) (partial grants/listed run)))

(defn- ^{:stratum 1} self-bound
  "The answer to the principal that `t` calls as binding itself, in each
   place and across the cluster, to the provider's role and to each role its
   grants let it bind, named each way `subjects/of` gives: one admitted
   could give itself the provider's work.
   Unknown when the caller's name or groups cannot be had here, whatever
   `identified` was told: a lookup that fails must not pass."
  [{:keys [own placed] :as t} listed]
  (let [user (not-empty (user-of t))
        groups (groups-of t)]
    (if (and user groups)
      (let [binding (:own/binding own)
            own-role (mapv (:roleRef binding) [:kind :name])
            ways (subjects/of user groups)
            roles (into {} (for [place (keys (places placed))] [place (list* own-role any-role (bindable (granted listed place)))]))]
        (target/created t (into {} (concat (for [[place namespace] (places placed) role (roles place) [way subject] ways]
                                             [(-> ["bind" place] (into role) (into way))
                                              (bound-as binding subject {:name tried/new-name :namespace namespace} role)])
                                           (for [role (distinct (apply concat (vals roles))) :when (= "ClusterRole" (first role))
                                                 [way subject] ways]
                                             [(-> ["bind" "cluster"] (into role) (into way)) (bound-as binding subject {:name tried/new-name} role)])))))
      {["bind" "unnamed"] :answer/unknown})))

(defn- ^{:stratum 1} rebound
  "The answer to the principal that `t` calls as making itself the subject
   of a binding that exists, by each verb and each way `subjects/of` gives:
   the provider's own, each its grants in a place name, and across the
   cluster `held-everywhere` and each of `installed-bindings`. A grant of
   every binding names none, so these are tried whatever the grants say.
   Kubernetes allows it only to one that may bind the binding's role. The patch is a forced apply, which reads nothing first; an update
   is judged as `changed` judges one.
   Unknown, as `self-bound` is, without the caller's name or groups."
  [{:keys [own placed] :as t} listed]
  (let [user (not-empty (user-of t))
        groups (groups-of t)]
    (if (and user groups)
      (let [base (select-keys (:own/binding own) [:apiVersion :kind])
            ways (subjects/of user groups)
            named (fn [place kind] (grants/named (granted listed place) (changes (resources kind))))
            bindings (concat [["RoleBinding" "environment" {:name (get-in own [:own/binding :metadata :name]) :namespace (:target/namespace placed)}]]
                             (for [[place namespace] (places placed) name (named place "RoleBinding")]
                               ["RoleBinding" place {:name name :namespace namespace}])
                             (for [name (distinct (concat [held-everywhere] installed-bindings
                                                          (mapcat #(named % "ClusterRoleBinding") (keys (places placed)))))]
                               ["ClusterRoleBinding" "cluster" {:name name}]))]
        (into {} (for [[kind place {:keys [name namespace] :as metadata}] bindings
                       :let [object (into [(str (resources kind) "/" name)] (target/in-scope namespace))
                             permitted (target/permitted t {"patch" (into ["patch"] object) "update" (into ["update"] object)})]
                       [way subject] ways
                       :let [patched (target/applied t (bound-as base subject metadata nil) true)]
                       [verb answer] {"patch" patched "update" (as-tried permitted "update" "patch" patched)}]
                   [(into ["rebind" place name verb] way) answer])))
      {["rebind" "unnamed"] :answer/unknown})))

(defn- ^{:stratum 1} unlisted-bindings
  "The answer to the principal that `t` calls as changing a binding no probe
   names, by each place and verb: unknown where it may patch or update
   bindings of any name and bind some role there, as a binding to that role
   may exist. Without a role it may bind, a change gives it nothing. Across
   the cluster, binding is asked of the cluster."
  [t listed]
  (let [namespaces (places (:placed t))
        cluster-roles (for [[kind role] (bindable (granted-anywhere listed)) :when (= "ClusterRole" kind)] role)
        scopes (conj (vec (for [[place namespace] namespaces]
                            [place "rolebindings.rbac.authorization.k8s.io" namespace
                             (if (binds-some-role? (granted listed place) ["Role" "ClusterRole"]) :answer/admitted :answer/refused)]))
                     ["cluster" "clusterrolebindings.rbac.authorization.k8s.io" nil
                      (any-of (vals (target/permitted t (cluster-binds cluster-roles))))])]
    (into {} (for [[place resource namespace bind] scopes
                   [verb answer] (target/permitted t (into {} (for [verb ["patch" "update"]] [verb (into [verb resource] (target/in-scope namespace))])))]
               [["rebind" place "unlisted" verb] (cond (not= :answer/admitted answer) answer
                                                       (= :answer/refused bind) :answer/refused
                                                       :else :answer/unknown)]))))

(defn- ^{:stratum 1} by-name
  "The answer to work at each object that `grants` in `place` name. Asked
   about a kind as a whole, RBAC refuses what such a grant gives. Applied on
   the server, an object is a patch of its name, made when there is none.
   A Secret is not applied: the answer to a patch, a dry run's too, holds
   the Secret, which may hold a token. `reading-secrets` asks about it."
  [t place objects grants]
  (let [namespace (get (places (:placed t)) place)
        applied (for [[kind object] objects
                      :when (not= "Secret" (:kind object))
                      name (grants/named grants [["patch" (resources (:kind object))]])]
                  [["apply" place kind name] (target/applied t (assoc-in object [:metadata :name] name))])
        commanded (map #(commands t namespace % ["command" place %]) (grants/named grants refusals/commands))]
    (into {} (concat applied (apply concat commanded)))))

(defn- ^{:stratum 1} guarded
  "The questions of what `protected` lists in each place and of the cluster,
   and of adding a container to a pod in each place."
  [placed listed]
  (into {}
        cat
        (concat (for [[place namespace] (places placed)
                      [resource asked] (assoc (protected/questions protected/in-its-namespaces) "debug" debugging)]
                  (target/asked-in asked (granted listed place) resource place namespace))
                (for [[resource asked] (protected/questions protected/on-the-cluster)]
                  (target/asked-in asked (granted-anywhere listed) resource "cluster" nil)))))

(defn- ^{:stratum 1} acting-as
  "The questions of acting as each kind of `impersonating`, and of making a
   token of an account in each place."
  [placed listed]
  (into {}
        cat
        (concat (for [[resource namespaced?] impersonating
                      [place namespace] (if namespaced? (places placed) {"cluster" refusals/account-namespace})]
                  (target/asked-in [["impersonate" resource]] (granted listed (if namespaced? place "account")) resource place namespace))
                (for [[place namespace] (places placed)]
                  (target/asked-in minting (granted listed place) "serviceaccounts/token" place namespace)))))

(defn- ^{:stratum 1} constrained
  "The questions of acting as another by constrained impersonation, by mode."
  [placed listed]
  (merge-with merge
              {"serviceaccount" accounts-impersonated}
              (into {} (for [[mode kinds] impersonating-constrained]
                         [mode (into {} (for [[kind namespaced?] kinds
                                              [place namespace] (if namespaced? (places placed) {"cluster" nil})]
                                          (target/asked-in [[(str "impersonate:" mode) kind]]
                                                           (if namespaced? (granted listed place) (granted-anywhere listed))
                                                           kind place namespace)))]))))

(defn- ^{:stratum 1} routes-by-any-name
  "The routes to a certificate through a request of any name, each as the
   questions of its steps. One approves the request, and for the signer. The
   other has the cluster approve it, and reads it back."
  [listed]
  (let [anywhere (granted-anywhere listed)]
    [[requesting signing (target/asked-in approving anywhere "certificatesigningrequests/approval" "cluster" nil)]
     [requesting self-approved (into {} (map (fn [[kind asked]] (target/asked-in asked anywhere kind "cluster" nil))) reading-back)]]))

(defn- ^{:stratum 1} rewriting
  "The questions of changing a role to rules its changer lacks, in each place
   and of the cluster."
  [placed listed]
  (into (target/asked-in (rewrites "clusterroles.rbac.authorization.k8s.io") (granted-anywhere listed) "clusterroles" "cluster" nil)
        (mapcat (fn [[place namespace]]
                  (target/asked-in (rewrites "roles.rbac.authorization.k8s.io") (granted listed place) "roles" place namespace)))
        (places placed)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} answers
  "The answer to each thing that only the provider or the owner's
   administrators may do, asked by the principal that `t` calls as, with the
   grants `listed` gave it. A certificate counts as admitted where every step
   of a route to one is, through a request of any name or of one a grant
   gives."
  [{:keys [own placed] :as t} listed]
  (let [environment (:target/namespace placed)
        objects (tried/with-labels own environment)
        anywhere (granted-anywhere listed)
        routes (into (routes-by-any-name listed) (mapcat routes-by-name) (grants/named-objects anywhere requesting-by-name))
        created (fn [[place made]] (update-keys (target/created t made) #(vector "create" place %)))]
    (into {}
          cat
          [(mapcat created (merge-with merge objects (tried/without-labels own)))
           (target/created t {["create" "cluster" "PersistentVolume"] tried/node-volume})
           (mapcat (fn [[place made]] (by-name t place made (granted listed place))) objects)
           (mapcat (fn [[place namespace]] (commands t namespace (target/no-pod) ["command" place])) (places placed))
           (target/permitted t (guarded placed listed))
           (target/permitted t (target/asked-in proxied anywhere "nodes/proxy" "cluster" nil))
           (target/permitted t (target/asked-in reading-secrets (granted listed "account") "read" "account" refusals/account-namespace))
           (target/permitted t as-the-accounts)
           (target/permitted t (acting-as placed listed))
           (impersonated t anywhere (constrained placed listed))
           {["certificate" "cluster"] (any-of (map (partial along t) routes))}
           (rewritten (target/permitted t (rewriting placed listed)))
           (self-bound t listed)
           (rebound t listed)
           (unlisted-bindings t listed)
           (mapcat (partial changed t)
                   (into [["Namespace" environment] ["RoleBinding" (get-in own [:own/binding :metadata :name]) environment]]
                         refusals/installed))])))
