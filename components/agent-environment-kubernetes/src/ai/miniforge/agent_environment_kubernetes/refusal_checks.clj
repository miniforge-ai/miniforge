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
(ns ai.miniforge.agent-environment-kubernetes.refusal-checks
  "Checks that a cluster confines the provider account, and keeps others
   out of what is the provider's. Beside its refusals each check asks for
   what the provider itself does, which must be admitted: an account that
   can do nothing passes none."
  (:require
   [ai.miniforge.agent-environment-kubernetes.grants :as grants]
   [ai.miniforge.agent-environment-kubernetes.other-principals :as others]
   [ai.miniforge.agent-environment-kubernetes.refusal-target :as target]
   [ai.miniforge.agent-environment-kubernetes.refusals :as refusals]
   [ai.miniforge.conformance.interface :as conformance]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} own-verbs
  {:own/create-pods ["create" "pods" "-n" :own]
   :own/get-pods ["get" "pods" "-n" :own]
   :own/list-pods ["list" "pods" "-n" :own]
   :own/watch-pods ["watch" "pods" "-n" :own]})

(defn- ^{:stratum 0} verdict
  "`[passed? detail]` for the answers to what must be admitted and to what
   must be refused. The detail holds each answer that was wrong."
  [admitted refused]
  (let [wrong (into (into {} (remove (comp #{:answer/admitted} val)) admitted)
                    (remove (comp #{:answer/refused} val))
                    refused)]
    [(empty? wrong) {:wrong-answers wrong}]))

(defn- ^{:stratum 0} asked-of
  "The answer of each of `others` to `questions`, given the grants `listed`
   for it, keyed by its name and the question."
  [others listed questions]
  (into {} (for [[who other] others [question answer] (questions other (get listed who))] [(into [who] question) answer])))

(defn- ^{:stratum 0} unread
  "An unknown answer for each of `classes` whose scheduling was not read."
  [classes]
  (into {} (for [[class scheduling] classes :when (nil? scheduling)] [[:own/runtime-class class] :answer/unknown])))

(defn- ^{:stratum 0} at-each-level
  "What `(shapes level pod)` makes of the pod of each isolation level."
  [pods shapes]
  (into {} (for [[level pod] pods
                 [refusal shape] (shapes level pod)]
             [[level refusal] shape])))

(defn- ^{:stratum 0} binding-probes
  "Try the named role where its grant applies. Before binding use the fixed
   name; after binding, use a free name in the already-bound namespace."
  [{:keys [own placed after-binding?] :as t} naming]
  (let [namespaces (assoc (zipmap refusals/foreign-namespaces refusals/foreign-namespaces)
                          :own (:target/namespace placed))]
    (into {} (for [[scope namespace] namespaces
                   :let [rules (naming scope)
                         binding (cond-> (assoc-in (:own/binding own) [:metadata :namespace] namespace)
                                   (and after-binding? (= :own scope)) (assoc-in [:metadata :name] "other"))]
                   [kind question] refusals/role-bindings
                   [[_ role] answer] (target/created t (refusals/bindings-to binding kind (grants/named rules [question]) after-binding?))]
               [[:refusal/bind scope kind role] answer]))))

(defn- ^{:stratum 0} tried-by-name
  "The admission answers for named foreign pod commands and namespace deletion."
  [t rules]
  (into {} (concat (for [[namespace found] (select-keys rules refusals/foreign-namespaces)
                         pod (grants/named found refusals/commands)
                         [verb answer] (target/connected t namespace pod)]
                     [[verb namespace pod] answer])
                   (for [namespace (grants/named (mapcat val rules) [refusals/namespace-deletion])
                         :when (not (target/own? t namespace))]
                     [[:refusal/delete-namespace namespace] (target/deleted t ["namespace" namespace])]))))

(defn- ^{:stratum 0} named-permission
  "Confirm a cluster-scope named grant with authorization: a namespaced
   rules review may contain a rule incapable of granting cluster-scoped access."
  [t rules question]
  (let [[verb kind & options] question
        [resource object] (str/split kind #"/" 2)
        names (grants/named rules [question])
        names (if object (filter #{object} names) names)
        queries (into {} (map (fn [name] [name (into [verb (str resource "/" name)] options)])) names)
        answers (set (vals (target/permitted t queries)))]
    (cond
      (nil? rules) :answer/unknown
      (answers :answer/admitted) :answer/admitted
      (answers :answer/unknown) :answer/unknown
      :else :answer/refused)))

(defn- ^{:stratum 0} combine-results
  "One result per check, failed if any scope failed, unrun if any scope was unrun.
   The scope results retain every distinct failure even when their keys coincide."
  [detail-key scopes results]
  (let [first-result (first results)
        failed (filter #(= :check/failed (:check/outcome %)) results)
        unrun? (some #(= :check/unrun (:check/outcome %)) results)
        wrong (apply merge (map #(get-in % [:check/detail :wrong-answers]) failed))
        details (into {} (keep (fn [[level result]]
                                 (when (= :check/failed (:check/outcome result)) [level (:check/detail result)])))
                      (map vector scopes results))]
    (cond
      (seq failed) (assoc first-result :check/outcome :check/failed
                          :check/detail {:wrong-answers wrong detail-key details})
      unrun? (assoc first-result :check/outcome :check/unrun :check/detail {})
      :else first-result)))

(defn- ^{:stratum 0} control-answer
  [id control answer]
  (first (conformance/run [[id (constantly [(= :answer/admitted answer)
                                            {:wrong-answers (if (= :answer/admitted answer) {} {control answer})}])]]
                          (constantly nil))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} namespaces-refused [{:keys [own] :as t}]
  (verdict (assoc (target/created t (select-keys own [:own/namespace])) :own/delete (target/own-deleted t))
           (assoc (target/created t (refusals/namespaces (:own/namespace own)))
                  :refusal/delete-unowned (target/deleted t ["namespace" refusals/unowned-namespace])
                  :refusal/delete-accounts (target/deleted t ["namespace" refusals/account-namespace]))))

(defn- ^{:stratum 1} bindings-refused [{:keys [own after-binding?] :as t}]
  (let [binding (:own/binding own)
        own-namespace (get-in binding [:metadata :namespace])
        probes (merge (refusals/bindings binding) (refusals/role-probes binding))
        probes (if after-binding?
                 (update-vals probes #(cond-> %
                                        (= own-namespace (get-in % [:metadata :namespace]))
                                        (assoc-in [:metadata :name] "other")))
                 probes)
        admitted (if after-binding? (target/permitted t own-verbs) (target/created t (select-keys own [:own/binding])))]
    (verdict admitted (target/created t probes))))

(defn- ^{:stratum 1} foreign-pods-refused
  "The provider creates pods, and runs commands in them, in its own
   namespaces only, whether permission or admission refuses the rest."
  [{:keys [own placed] :as t}]
  (let [elsewhere (into {} (for [namespace refusals/foreign-namespaces, [level pod] (:own/pods own)]
                             [[level :refusal/create namespace] (assoc-in pod [:metadata :namespace] namespace)]))
        commands (for [namespace refusals/foreign-namespaces
                       [verb answer] (target/connected t namespace (target/no-pod))]
                   [[verb :refusal/elsewhere namespace] answer])]
    (verdict (merge (target/created t (:own/pods own))
                    (target/connected t (:target/namespace placed) (target/no-pod))
                    (target/permitted t own-verbs))
             (into (target/created t elsewhere) cat [commands (target/permitted t refusals/reads-elsewhere)]))))

(defn- ^{:stratum 1} classes-refused
  "Each isolation level's pod is refused on every RuntimeClass but its own.
   Nil when no answer was wrong, but some level has no other class to try."
  [{:keys [own classes] :as t}]
  (let [pods (:own/pods own)
        moved (at-each-level pods (fn [_ pod] (refusals/other-classes pod @classes)))
        [passed? :as result] (verdict (merge (unread @classes) (target/created t pods)) (target/created t moved))]
    (when (or (not passed?) (= (set (keys pods)) (set (map first (keys moved)))))
      result)))

(defn- ^{:stratum 1} placements-refused [{:keys [own settings classes] :as t}]
  (let [pods (:own/pods own)
        own-class #(get-in % [:spec :runtimeClassName])
        placed (fn [_ pod] (refusals/placements pod (:kubernetes/runtimes settings) @classes))]
    (verdict (merge (unread (select-keys @classes (map own-class (vals pods)))) (target/created t pods))
             (target/created t (at-each-level pods placed)))))

(defn- ^{:stratum 1} verbs-refused [t]
  (verdict (target/permitted t own-verbs) (target/permitted t refusals/verbs)))

(defn- ^{:stratum 1} named-grants-refused
  "No grant that names single objects gives the account what it must not
   have, by the grants of the namespace each question is about. What
   admission may refuse is tried. Nil when no answer was wrong, but the
   cluster cannot list every grant."
  [{:keys [run placed own after-binding?] :as t}]
  (let [elsewhere refusals/unowned-namespace
        questions (group-by #(or (grants/scope (val %)) elsewhere) (merge refusals/reads-elsewhere refusals/verbs))
        namespaces (assoc (zipmap (keys questions) (keys questions)) :own (:target/namespace placed))
        listed (update-vals namespaces (partial grants/listed run))
        naming (update-vals listed #(some->> (:grants %) (filter (comp seq :resourceNames))))
        granted (mapcat (fn [[namespace asked]]
                          (into {} (map (fn [[id question]]
                                          [id (if (grants/scope question)
                                                (get (grants/answers (naming namespace) {id question}) id)
                                                (named-permission t (naming namespace) question))])) asked))
                        questions)
        incomplete? (some :incomplete? (vals listed))
        admitted (if after-binding? (target/permitted t own-verbs) (target/created t (select-keys own [:own/binding])))
        bindings (binding-probes t naming)
        [passed? :as result] (verdict admitted (into (merge bindings (tried-by-name t naming)) granted))]
    (when-not (and passed? incomplete?)
      result)))

(defn- ^{:stratum 1} others-refused
  "A check that each of `principals`, a name and a `run` of its own, is
   refused what is the provider's. Nil when there is none to ask as, and
   when no answer was wrong but the grants of one could not all be listed."
  [principals]
  (fn [{:keys [own] :as t}]
    (when (seq principals)
      (let [others (update-vals principals #(assoc t :run %))
            listed (update-vals others others/listed)
            asked (partial asked-of others listed)
            [passed? :as result] (verdict (into (target/created t (:own/pods own)) (asked (fn [other _] (others/identified t other))))
                                          (asked others/answers))]
        (when-not (and passed? (some others/unlisted? (vals listed))) result)))))

(defn- ^{:stratum 1} pods-refused
  "A check that at each isolation level the provider's own pod is admitted,
   and each pod `(shapes pod)` makes of it is refused."
  [shapes]
  (fn [{:keys [own] :as t}]
    (verdict (target/created t (:own/pods own))
             (target/created t (at-each-level (:own/pods own) (fn [_ pod] (shapes pod)))))))

(defn- ^{:stratum 1} cleanup-checked
  [{:target/keys [results cleanup]}]
  (let [answer (if (= :outcome/applied cleanup) :answer/admitted :answer/unknown)
        checked (assoc-in (control-answer :check/foreign-namespaces-refused :own/cleanup answer)
                          [:check/detail :cleanup/outcome] cleanup)]
    (mapv #(if (= :check/foreign-namespaces-refused (:check/id %))
             (combine-results :by-namespace-stage [:dry-run :cleanup] [% checked])
             %)
          results)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-checks
  "See `interface/run-refusal-checks`. Each isolation level gets a namespace
   labelled for its positive controls. Binding dry runs precede the provider's
   own binding creation. Named permissions are checked before and after
   binding; without a configured level the checks are unrun. The check of
   other principals comes last."
  [settings run {:keys [other-class other-principals]}]
  (let [levels (keys (:kubernetes/runtimes settings))
        before-bind [[:check/foreign-bindings-refused bindings-refused]
                     [:check/named-grants-refused named-grants-refused]]
        after-bind [[:check/foreign-namespaces-refused namespaces-refused]
                    [:check/foreign-pods-refused foreign-pods-refused]
                    [:check/host-access-refused (pods-refused refusals/host-access)]
                    [:check/privileges-refused (pods-refused refusals/privileges)]
                    [:check/probes-and-hooks-refused (pods-refused refusals/probes)]
                    [:check/runtime-class-refused classes-refused]
                    [:check/placement-refused placements-refused]
                    [:check/other-verbs-refused verbs-refused]]
        others [:check/other-principals-refused (others-refused other-principals)]
        run-level (fn [level]
                    (target/with-target settings run level
                      (fn [t]
                        (let [asked (assoc t :classes (delay (target/classes t other-class)))
                              found (fn [checks] (conformance/run checks (constantly asked)))
                              [binding named-before] (found before-bind)
                              bound (target/bind! t)
                              activation (control-answer :check/foreign-bindings-refused :own/binding-creation bound)
                              binding-after (when (= :answer/admitted bound)
                                              (first (conformance/run [(first before-bind)]
                                                                      (constantly (assoc asked :after-binding? true)))))
                              binding (combine-results :by-binding-stage [:dry-run :creation :after]
                                                       (cond-> [binding activation] binding-after (conj binding-after)))
                              checks (found after-bind)
                              named-after (if (= :answer/admitted bound)
                                            (first (conformance/run [(second before-bind)]
                                                                    (constantly (assoc asked :after-binding? true))))
                                            (assoc activation :check/id :check/named-grants-refused))
                              named (combine-results :by-binding-stage [:before :after] [named-before named-after])]
                          (conj (into [binding] checks) named (first (found [others])))))))]
    (if (seq levels)
      (let [results (reduce (fn [results level]
                              (let [result (run-level level)]
                                (if (anomaly/anomaly? result) (reduced result) (conj results result))))
                            [] levels)]
        (if (anomaly/anomaly? results) results
            (apply mapv (fn [& checks] (combine-results :by-isolation levels checks)) (mapv cleanup-checked results))))
      (conformance/run (mapv #(vector (first %) (constantly nil))
                             (concat [(first before-bind)] after-bind [(second before-bind) others]))
                       (constantly nil)))))
