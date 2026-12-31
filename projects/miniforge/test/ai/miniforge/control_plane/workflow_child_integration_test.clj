;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-child-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-child :as child]
            [ai.miniforge.control-plane.interface.workflow-start :as start]
            [ai.miniforge.control-plane.workflow-identity-fixtures :as fixture]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.workflow-identity.interface :as identity]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} parent! [root dir]
  (let [{:keys [host request actor submitted] :as sample} (fixture/scenario root dir)
        resolve! (fn [r a] (assoc (fixture/resolution r a) :execution/allowed-runtime-classes #{:vm :k8s}))
        trusted (assoc-in host [:controller :resolve-inputs] resolve!)]
    (is (= ::fixture/launched ((start/launcher trusted) request actor)))
    (let [[_ owner claims] (first @submitted)]
      (assoc sample :parent owner :signed claims))))

(defn- ^{:stratum 0} target [{:keys [host parent actor signed stopped?]} dir]
  (let [id (random-uuid)
        ticket (atom nil)
        link (atom nil)
        sent (atom [])
        stop (ref false)
        allowed? (fn [a p claims child] (= [actor parent signed id] [a p claims (:workflow/id child)]))
        launch (fn [p owner claims copies] (fn [] (swap! sent conj [p owner claims copies @link]) ::submitted))
        ports (assoc host :directory (constantly dir)
                     :stop-flag (fn [run] (if (= id run) stop stopped?))
                     :read-parent! (fn [a run] (when (= [actor id] [a run]) parent))
                     :authorize-delegation? allowed?
                     :consume-child! (fn [a p subject] (compare-and-set! ticket nil [a p subject]))
                     :retain-child-start! (fn [p owner receipt] (compare-and-set! link nil [p owner receipt]))
                     :prepare-child! launch)]
    {:target ports :request {:workflow/id id} :ticket ticket :link link :sent sent :stop stop}))

(defn- ^{:stratum 0} resolve-with [host path value]
  (assoc-in host [:controller :resolve-inputs] (fn [r a] (assoc-in (fixture/resolution r a) path value))))

(defn- ^{:stratum 0} transfer! [root parent]
  (let [attempt (select-keys parent [:workflow/attempt-id :authority/fence-generation])
        next-owner (grant/advance-run-attempt! root (:workflow/id parent) (:workflow/identity-digest parent) attempt)]
    (is (= 2 (get-in next-owner [:authority/attempt :authority/fence-generation])))))

(defn- ^{:stratum 0} observe-read! [reads operate! root op budget]
  (swap! reads conj [(:record/operation op) (:record/id op)])
  (operate! root op budget))

(defn- ^{:stratum 0} observe-turn! [budgets read! guard! root id budget stop prepare!]
  (swap! budgets conj [id (:launch/record-count budget)])
  (with-redefs [durability/operate-record! read!]
    (guard! root id budget stop prepare!)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} confirmed! [{:keys [parent actor]} {:keys [target request ticket link sent]}]
  (let [launch! (child/launcher target)
        reads (atom [])
        budgets (atom [])
        read! (partial observe-read! reads durability/operate-record!)
        guard! (partial observe-turn! budgets read! durability/with-current-record!)]
    (with-redefs [durability/with-current-record! guard!]
      (is (= ::submitted (launch! request actor)))
      (is (= (repeat 3 [:read (str (:workflow/id parent))]) @reads))
      (is (anomaly/any-anomaly? (launch! request actor)))
      (is (= [[(str (:workflow/id request)) (inc (count @reads))]] @budgets))))
  (let [[source owner claims copies proof] (first @sent)
        receipt (last @link)
        scope (select-keys (:pin target) [:tenant/id :authority/root-id])
        subject (merge scope request (select-keys owner [:workflow/identity-digest]))]
    (is (= 1 (count @sent)))
    (is (= [actor parent subject] @ticket))
    (is (= parent source))
    (is (= [parent owner receipt] proof @link))
    (is (not= (:workflow/id parent) (:workflow/id owner)))
    (is (not= (:workflow/identity-digest parent) (:workflow/identity-digest owner)))
    (is (= #{:k8s} (:execution/allowed-runtime-classes claims)))
    (is (= 6 (count copies)))
    (is (journal/verified? (:controller target) owner receipt))
    (is (not (journal/verified? (:controller target) parent receipt)))))

(defn- ^{:stratum 1} refusal! [{:keys [parent actor stopped?]} {:keys [target request sent link ticket]}]
  (let [start! (child/launcher target)]
    (is (anomaly/any-anomaly? (start! request (random-uuid))))
    (doseq [r [(:workflow/id request) (assoc request :launch/record-count 4)
               (assoc request :parent parent) (assoc request :execution/mode nil)
               (assoc request :workflow/id (:workflow/id parent))]]
      (is (anomaly/any-anomaly? (start! r actor)))))
  (doseq [bad [(dissoc target :consume-child!)
               (assoc target :stop-flag (constantly stopped?))
               (assoc target :read-parent! (constantly (assoc parent :workflow/attempt-id (random-uuid))))
               (assoc target :authorize-delegation? (constantly :yes))
               (assoc-in target [:controller :qualified-target?] (constantly false))
               (assoc-in target [:controller :authorize?] (constantly false))
               (resolve-with target [:execution/allowed-runtime-classes] #{:docker})
               (resolve-with target [:policy/revision] "other")
               (resolve-with target [:inputs :policy/baseline] {:revision "r2"})
               (resolve-with target [:inputs :execution/constraints] {:network :allow})]]
    (is (anomaly/any-anomaly? ((child/launcher bad) request actor))))
  (let [permissive (resolve-with target [:execution/local-permitted?] true)]
    (is (anomaly/any-anomaly? ((child/launcher permissive) (assoc request :execution/mode :local) actor))))
  (is (nil? (identity/load-admission (:controller target) (:workflow/id request))))
  (is (and (empty? @sent) (nil? @link) (nil? @ticket))))

(defn- ^{:stratum 1} late! [root {:keys [parent actor stopped?]} {:keys [target request link sent]} fault]
  (let [before (fn [& args]
                 (case fault
                   :stop (dosync (ref-set stopped? true))
                   :transfer (transfer! root parent))
                 (apply (:prepare-child! target) args))
        host (case fault
               :denied (assoc target :authorize-start? (constantly false))
               :spent (assoc target :consume-child! (constantly :unknown))
               :lost (assoc target :retain-child-start! (constantly nil))
               :revoked (assoc target :authorize-delegation? (fn [& _] (nil? @link)))
               (assoc target :prepare-child! before))]
    (is (anomaly/any-anomaly? ((child/launcher host) request actor)))
    (is (= (contains? #{:revoked :transfer :stop} fault) (some? @link)))
    (is (empty? @sent))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} delegated-child
  (native/call-with-root
   (fn [root]
     (doseq [fault [nil :denied :spent :lost :revoked :stop :transfer]]
       (support/with-directory
         (fn [dir]
           (let [parent (parent! root dir)]
             (support/with-directory
               (fn [child-dir]
                 (let [sample (target parent child-dir)]
                   (if fault
                     (late! root parent sample fault)
                     (do (refusal! parent sample) (confirmed! parent sample)))))))))))))

(comment ::parent-and-child)
