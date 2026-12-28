;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-runtime-test
  (:require [ai.miniforge.control-plane.interface.workflow-runtime :as runtime]
            [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.interface :as identity]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} scenario [mode allowed]
  (let [id (random-uuid)
        inputs {:workflow/definition {:workflow/id :build :workflow/version "1"}
                :workflow/spec {} :workflow/intent {} :workflow/contract {}
                :execution/constraints {} :policy/baseline {}}
        entries (atom {})
        copies (atom {})
        controller {:issuer "test" :custody (signing/memory-custody)
                    :authority/root-id "test" :tenant/id (random-uuid)
                    :store entries :qualified-target? (constantly true)
                    :ledger {:durable? (constantly true) :one-based-contiguous? (constantly true)
                             :read-entry (fn [db k] (get @db k))
                             :write-entry! (fn [db k rev value]
                                             (let [row {:ledger/revision (inc (or rev 0)) :ledger/entry value}]
                                               (get (swap! db assoc k row) k)))}
                    :authorize? (constantly true)
                    :resolve-inputs (fn [_ actor] {:inputs inputs :principal/id actor :policy/revision "1"
                                                   :execution/allowed-runtime-classes allowed
                                                   :execution/local-permitted? true})
                    :retain-snapshot! (fn [k digest data] (swap! copies assoc [k digest] data) true)
                    :read-snapshot (fn [k digest] (get @copies [k digest]))}
        run (identity/admit! controller {:workflow/id id :execution/mode mode} (random-uuid))
        owner {:workflow/id id :workflow/identity-digest (:identity/digest run)
               :workflow/attempt-id (random-uuid) :authority/fence-generation 1}
        calls (atom [])
        evidence (atom [])]
    {:owner owner :calls calls :evidence evidence
     :host {:controller controller :current? #(= owner %)
            :executor-types [:unknown :worktree :docker :kubernetes :vm :wasm]
            :policy? (constantly true)
            :available? (fn [executor] (swap! calls conj executor) true)
            :retain! (fn [choice _] (swap! evidence conj choice) true)}}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} allow-only-the-signed-runtime
  (doseq [[executor runtime-class] [[:kubernetes :k8s] [:docker :docker] [:vm :vm]
                                    [:wasm :wasm] [:worktree :worktree]]]
    (let [mode (if (= :worktree executor) :local :governed)
          {:keys [host owner calls evidence]} (scenario mode #{runtime-class})
          target (assoc host :observe! (constantly runtime-class))
          choice (runtime/select target owner :worktree)
          receipt {:executor-type executor}]
      (is (= [executor] @calls))
      (is (= runtime-class (:evidence/runtime-class choice)))
      (is (false? (runtime/confirm! target owner choice {:executor-type :unknown})))
      (is (false? (runtime/confirm! (assoc host :observe! (constantly :other)) owner choice receipt)))
      (is (false? (runtime/confirm! (assoc target :policy? (constantly false)) owner choice receipt)))
      (is (empty? @evidence))
      (is (true? (runtime/confirm! target owner choice receipt)))
      (is (= [choice] @evidence)))))

(deftest ^{:stratum 1} preference-never-adds-a-provider
  (let [{:keys [host owner calls]} (scenario :governed #{:k8s :docker})
        choice (runtime/select host owner :kubernetes)]
    (is (= [:kubernetes] @calls))
    (is (false? (runtime/confirm! (assoc host :observe! (constantly :docker)) owner choice
                                  {:executor-type :docker})))
    (is (nil? (runtime/select host owner :k8s)))
    (is (nil? (runtime/select host (assoc owner :workflow/attempt-id (random-uuid)) nil)))
    (is (nil? (runtime/select (assoc host :executor-types [:worktree]) owner :docker)))
    (is (nil? (runtime/select (assoc host :policy? (constantly false)) owner nil)))
    (is (nil? (runtime/select (assoc-in host [:controller :qualified-target?] (constantly false)) owner nil)))
    (is (= [:kubernetes] @calls))
    (is (= :docker (:executor-type (runtime/select host owner nil))))
    (is (= [:kubernetes :docker] @calls))))

(deftest ^{:stratum 1} recheck-after-provider-interaction
  (let [{:keys [host owner evidence]} (scenario :governed #{:k8s})
        live (atom true)
        target (assoc host :current? (fn [_] @live))
        choice (runtime/select target owner nil)
        receipt {:executor-type :kubernetes}]
    (is (nil? (runtime/select (assoc target :available? (fn [_] (reset! live false) true)) owner nil)))
    (reset! live true)
    (is (false? (runtime/confirm! (assoc target :observe! (fn [_ _] (reset! live false) :k8s))
                                  owner choice receipt)))
    (is (empty? @evidence))
    (is (false? (runtime/confirm! (assoc host :observe! (constantly :k8s) :retain! (constantly nil))
                                  owner choice receipt)))))

(deftest ^{:stratum 1} unavailable-executors-never-widen-the-signed-set
  (doseq [available [#{:docker :worktree} #{:worktree} #{}]]
    (let [{:keys [host owner calls]} (scenario :governed #{:k8s :docker})
          target (assoc host :available? (fn [executor]
                                           (swap! calls conj executor)
                                           (contains? available executor)))
          choice (runtime/select target owner :kubernetes)]
      (is (= [:kubernetes :docker] @calls))
      (if (contains? available :docker)
        (is (= {:owner owner :executor-type :docker :evidence/runtime-class :docker} choice))
        (is (nil? choice))))))

(comment ::runtime-contract)
