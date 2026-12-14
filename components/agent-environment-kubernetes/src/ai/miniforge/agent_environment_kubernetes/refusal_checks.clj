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
  "Checks that a cluster confines the provider account. Beside its refusals
   each check asks for what the provider itself does, which must be
   admitted: an account that can do nothing passes none."
  (:require
   [ai.miniforge.agent-environment-kubernetes.refusal-target :as target]
   [ai.miniforge.agent-environment-kubernetes.refusals :as refusals]
   [ai.miniforge.conformance.interface :as conformance]))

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

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} namespaces-refused [{:keys [own] :as t}]
  (verdict (target/created t (select-keys own [:own/namespace]))
           (assoc (target/created t (refusals/namespaces (:own/namespace own)))
                  :refusal/delete-unowned (target/deleted t refusals/unowned-namespace))))

(defn- ^{:stratum 1} bindings-refused [{:keys [own] :as t}]
  (verdict (target/created t (select-keys own [:own/binding]))
           (target/created t (refusals/bindings (:own/binding own)))))

(defn- ^{:stratum 1} foreign-pods-refused
  "The provider creates pods, and runs commands in them, in its own
   namespaces only, whether permission or admission refuses the rest."
  [{:keys [own placed] :as t}]
  (let [elsewhere (update-vals (:own/pods own) #(assoc-in % [:metadata :namespace] refusals/unowned-namespace))]
    (verdict (merge (target/created t (:own/pods own))
                    (target/connected t (:target/namespace placed))
                    (target/permitted t own-verbs))
             (merge (target/created t (update-keys elsewhere #(vector % :refusal/create)))
                    (update-keys (target/connected t refusals/unowned-namespace) #(vector % :refusal/elsewhere))
                    (target/permitted t refusals/reads-elsewhere)))))

(defn- ^{:stratum 1} classes-refused
  "A check that each isolation level's pod is refused on every RuntimeClass
   but its own. Nil when no answer was wrong, but some level has no other
   class to try."
  [other-class]
  (fn [{:keys [own] :as t}]
    (let [pods (:own/pods own)
          classes (target/classes t other-class)
          unread (into {} (for [[class scheduling] classes :when (nil? scheduling)]
                            [[:own/runtime-class class] :answer/unknown]))
          moved (into {} (for [[level pod] pods
                               [refusal other] (refusals/other-classes pod classes)]
                           [[level refusal] other]))
          [passed? :as result] (verdict (merge unread (target/created t pods)) (target/created t moved))]
      (when (or (not passed?) (= (set (keys pods)) (set (map first (keys moved)))))
        result))))

(defn- ^{:stratum 1} verbs-refused [t]
  (verdict (target/permitted t own-verbs) (target/permitted t refusals/verbs)))

(defn- ^{:stratum 1} pods-refused
  "A check that at each isolation level the provider's own pod is admitted,
   and each pod `(shapes pod runtimes level)` makes of it is refused."
  [shapes]
  (fn [{:keys [own settings] :as t}]
    (verdict (target/created t (:own/pods own))
             (into {} (for [[level pod] (:own/pods own)
                            [refusal answer] (target/created t (shapes pod (:kubernetes/runtimes settings) level))]
                        [[level refusal] answer])))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-checks
  "See `interface/run-refusal-checks`. The checks share one namespace, as
   none changes it. The bindings come first: the provider's own is stored
   after them."
  [settings run {:keys [other-class]}]
  (target/with-target settings run
    (fn [t]
      (let [found (fn [checks] (conformance/run checks (constantly t)))
            bindings (found [[:check/foreign-bindings-refused bindings-refused]])]
        (target/bind! t)
        (into bindings
              (found [[:check/foreign-namespaces-refused namespaces-refused]
                      [:check/foreign-pods-refused foreign-pods-refused]
                      [:check/host-access-refused (pods-refused (fn [pod _ _] (refusals/host-access pod)))]
                      [:check/privileges-refused (pods-refused (fn [pod _ _] (refusals/privileges pod)))]
                      [:check/probes-and-hooks-refused (pods-refused (fn [pod _ _] (refusals/probes pod)))]
                      [:check/runtime-class-refused (classes-refused other-class)]
                      [:check/placement-refused (pods-refused refusals/placements)]
                      [:check/other-verbs-refused verbs-refused]]))))))
