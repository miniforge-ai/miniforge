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
(ns ai.miniforge.sandbox.orders-clone-integration-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-data.interface.clone :as data]
   [ai.miniforge.sandbox-http.orders-installation :as installation]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]
   [ai.miniforge.sandbox-http.baseline :as baseline]
   [ai.miniforge.sandbox-http.clone-access :as access]
   [ai.miniforge.sandbox-http.orders-clone :as clone]
   [ai.miniforge.sandbox.baseline-fixtures :as fixtures]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} side [spec]
  {:ticket (get-in spec [:binding :ticket]) :storage-id (random-uuid)
   :credential-digest (get-in spec [:credential-pin :verifier])})

(defn- ^{:stratum 0} lose-lock! [pair request]
  (doseq [step [:approval :lookup :storage]]
    (let [lock (java.util.concurrent.locks.ReentrantLock.)
          seen (atom []) original installation/lookup!
          visit! (fn [k] (swap! seen conj k) (when (= k step) (.unlock lock)) true)
          subject (-> pair
                      (assoc-in [(if (= step :storage) :source :destination) :service :fence] lock)
                      (assoc-in [:source :service :allowed?] (fn [& _] (visit! :approval)))
                      (assoc-in [:source :service :storage!] (fn [& _] (visit! :storage) (get-in request [:source :storage-id])))
                      (assoc :authorized? (fn [& _] (visit! :decision))))]
      (.lock lock)
      (try
        (with-redefs [installation/lookup! (fn [db scope] (let [pin (original db scope)] (visit! :lookup) pin))]
          (is (nil? (clone/deliver! subject request)))
          (is (not (.isHeldByCurrentThread lock)))
          (is (= step (peek @seen))))
        (finally (when (.isHeldByCurrentThread lock) (.unlock lock)))))))

(defn- ^{:stratum 0} stop-source! [pair request]
  (let [spec (get-in pair [:destination :spec])
        inspect env/initial-acquisition]
    (doseq [id [(:operation pair) (get-in request [:destination :ticket :operation])]]
      (let [calls (atom [])
            subject (assoc-in pair [:source :service :allowed?] (fn [& _] (swap! calls conj :source) true))
            state! (fn [_ op] (if (and (= id op) (seq @calls)) :requested :clear))
            lookup (fn [& args] (swap! calls conj :lookup) (apply inspect args))]
        (with-redefs [cancel/state! state! env/initial-acquisition lookup]
          (is (not (access/permitted? subject request :seed (:binding spec) (:pod spec))))
          (is (= [:source] @calls)))))))

(defn- ^{:stratum 0} stop-between! [pair request]
  (let [spec (get-in pair [:destination :spec])]
    (doseq [id [(:operation pair) (get-in request [:source :ticket :operation])
                (get-in request [:destination :ticket :operation])]]
      (let [calls (atom [])
            check! (fn [_ op _] (swap! calls conj op) true)
            state! (fn [_ op] (if (and (= id op) (seq @calls)) :requested :clear))]
        (with-redefs [cancel/state! state!]
          (is (not (access/permitted? (assoc pair :authorized? check!) request :seed (:binding spec) (:pod spec))))
          (is (= [:read-source] @calls)))))))

(defn- ^{:stratum 0} withdraw-destination! [pair request]
  (let [spec (get-in pair [:destination :spec])]
    (doseq [path [[:source :service :allowed?] [:authorized?]]]
      (let [allowed (atom true)
            subject (-> pair
                        (assoc-in [:destination :service :allowed?] (fn [& _] @allowed))
                        (assoc-in path (fn [& _] (reset! allowed false) true)))]
        (is (not (access/permitted? subject request :seed (:binding spec) (:pod spec))))
        (is (false? @allowed))))))

(defn- ^{:stratum 0} withdraw-data! [pair request side]
  (let [deliver! data/deliver!
        armed (atom false)
        allowed (atom true)
        subject (-> pair
                    (assoc-in [side :service :allowed?] (fn [& _] @allowed))
                    (assoc :authorized? (fn [& _] (when @armed (reset! allowed false)) true)))
        ledger (get-in pair [:destination :service :store :ledger])]
    (with-redefs [data/deliver! (fn [& args] (reset! armed true) (apply deliver! args))]
      (is (nil? (clone/deliver! subject request)))
      (is (false? @allowed))
      (is (empty? (store/entries ledger))))))

(defn- ^{:stratum 0} replace-allocation! [pair request side]
  (let [spec (get-in pair [:destination :spec])
        lookup! installation/lookup!
        op (get-in request [side :ticket :operation])]
    (doseq [field [:storage :installation]]
      (let [changed (atom false)
            armed (atom false)
            replace! (fn [& _] (when @armed (reset! changed true)) true)
            storage! (fn [& _] (when-not (and @changed (= :storage field)) (get-in request [side :storage-id])))
            pin! (fn [db scope] (when-not (and @changed (= :installation field) (= op (:operation scope))) (lookup! db scope)))
            subject (-> pair (assoc :authorized? replace!) (assoc-in [side :service :storage!] storage!))]
        (with-redefs [installation/lookup! pin!
                      data/deliver! (fn [ports r _ _]
                                      (reset! armed true)
                                      (is (not ((:authorized? ports) :create-destination r))))]
          (clone/deliver! subject request)
          (is @changed)
          (reset! changed false)
          (is (not (access/permitted? subject request :seed (:binding spec) (:pod spec))))
          (is @changed))))))

(defn- ^{:stratum 0} expire-source! [{:keys [deadline] :as pair} request]
  (let [{:keys [binding pod]} (get-in pair [:destination :spec])
        now (atom (.minusSeconds deadline 120))
        late (fn [& _] (reset! now (.minusSeconds deadline 5)) true)
        subject (assoc-in pair [:source :service :ports :clock] #(deref now))
        checks (atom 0)
        old (get-in pair [:destination :service :allowed?])]
    (is (.isBefore deadline (:expires-at ((get-in pair [:destination :service :live!]) nil))))
    (is (not (access/allocations? (assoc-in subject [:destination :service :allowed?] late) request :seed)))
    (reset! now (.minusSeconds deadline 120))
    (let [last-check! (fn [& args] (when (= 2 (swap! checks inc)) (late)) (apply old args))]
      (is (not (access/permitted? (assoc-in subject [:destination :service :allowed?] last-check!)
                                  request :seed binding pod))))))

(defn- ^{:stratum 0} withdraw-source! [pair request]
  (let [revision (java.util.concurrent.atomic.AtomicLong. 1)
        visible (atom true)
        reads (atom 0)
        source! (fn [& _] (swap! reads inc) @visible)
        target! (fn [& _]
                  (when (and (pos? @reads) @visible)
                    (.incrementAndGet revision)
                    (reset! visible false))
                  true)
        subject (-> pair
                    (assoc :authority-revision revision)
                    (assoc-in [:source :service :allowed?] source!)
                    (assoc-in [:destination :service :allowed?] target!))]
    (is (not (access/allocations? subject request :seed)))
    (is (false? @visible))
    (.incrementAndGet revision)
    (reset! visible true)
    (reset! reads 0)
    (is (nil? (clone/deliver! subject request)))
    (is (zero? @reads))
    (is (empty? (store/entries (get-in subject [:destination :service :store :ledger]))))))

(defn- ^{:stratum 0} stop-data! [pair request]
  (let [deliver! data/deliver!
        armed (atom false)
        count! (atom 0)
        subject (assoc pair :authorized? (fn [& _] (when @armed (swap! count! inc)) true))
        state! (fn [_ op] (if (and (= op (:operation pair)) (pos? @count!)) :requested :clear))
        ledger (get-in pair [:destination :service :store :ledger])]
    (with-redefs [cancel/state! state! data/deliver! (fn [& args] (reset! armed true) (apply deliver! args))]
      (is (nil? (clone/deliver! subject request)))
      (is (= 1 @count!))
      (is (empty? (store/entries ledger))))))

(defn- ^{:stratum 0} deny! [pair request]
  (let [deliver! #(clone/deliver! pair %)]
    (is (nil? (clone/deliver! (dissoc pair :operation) request)))
    (doseq [bad [(dissoc pair :deadline) (assoc pair :deadline (.plusSeconds (:deadline pair) 1))
                 (dissoc pair :authority-revision) (dissoc pair :revision) (assoc pair :revision 2)]]
      (is (nil? (clone/deliver! bad request))))
    (is (nil? (clone/deliver! (assoc pair :operation (random-uuid)) request)))
    (is (nil? (deliver! (assoc request :revision 2))))
    (is (nil? (deliver! (assoc request :project "elsewhere"))))
    (is (nil? (deliver! (assoc-in request [:destination :storage-id] (get-in request [:source :storage-id])))))
    (is (nil? (clone/deliver! (assoc-in pair [:source :service :storage!] (constantly (random-uuid))) request)))
    (is (nil? (clone/deliver! (assoc pair :authorized? (constantly false)) request)))
    (is (nil? (clone/deliver! (assoc-in pair [:source :service :allowed?] (constantly false)) request)))
    (is (nil? (clone/deliver! (assoc-in pair [:source :spec :pod] (str (random-uuid))) request)))
    (is (nil? (clone/deliver! (assoc-in pair [:source :spec :credential-pin :verifier] (apply str (repeat 64 "c"))) request)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exercise! [boundary service spec source _]
  (let [[destination other state] (fixtures/destination! (assoc service :duration 180) spec)
        request {:source (side spec) :destination (side other) :revision 1 :project "orders-copy"}
        allowed (atom true)
        op (fixtures/action! service spec :clone)
        permitted? (fn [id action r] (and @allowed (= op id) (= request r)
                                          (contains? #{:create-destination :read-source :seed :read} action)))
        from (constantly (get-in request [:source :storage-id]))
        to (constantly (get-in request [:destination :storage-id]))
        pair {:operation op :deadline (:expires-at ((:live! service) nil)) :authority-revision (java.util.concurrent.atomic.AtomicLong. 1) :revision 1
              :source {:service (assoc service :storage! from) :spec spec}
              :destination {:service (assoc destination :storage! to) :spec other} :authorized? permitted?}]
    (reset! (:acknowledge? source) true)
    (is (= {:revision 1} (baseline/deliver! service spec)))
    (is (= 1 (:ledger/revision (baseline/verify! service spec))))
    (deny! pair request)
    (lose-lock! pair request)
    (stop-source! pair request)
    (stop-between! pair request)
    (expire-source! pair request)
    (stop-data! pair request)
    (replace-allocation! pair request (if (= boundary :source) :source :destination))
    (withdraw-source! pair request)
    (withdraw-destination! pair request)
    (withdraw-data! pair request (if (= boundary :source) :source :destination))
    (is (empty? @(:calls state)))
    (let [execute! env/exec-on-workload!]
      (with-redefs [env/exec-on-workload! (fn [& args] (is (= (:deadline pair) (last args))) (apply execute! args))]
        (is (nil? (clone/deliver! pair request)))))
    (is (nil? (clone/deliver! pair request)))
    (is (= [:seed] @(:calls state)))
    (reset! allowed false)
    (is (nil? (clone/reconcile! pair request)))
    (reset! allowed true)
    (is (= 1 (:ledger/revision (clone/reconcile! pair request))))
    (case boundary
      :action (do
                (fixtures/stop! service op 1)
                (let [next-id (fixtures/action! service spec :clone)
                      later (assoc pair :operation next-id :authorized? (fn [id _ r] (and (= next-id id) (= request r))))]
                  (is (not= op next-id))
                  (is (nil? (clone/reconcile! later request)))))
      :source (let [cancel! (fn [id action r]
                              (when (= :read action)
                                (fixtures/stop! service (get-in request [:source :ticket :operation]) 3))
                              (permitted? id action r))]
                (is (not (access/permitted? (assoc pair :authorized? cancel!)
                                            request :read (:binding other) (:pod other))))))
    (is (nil? (clone/reconcile! pair request)))
    (is (= [:seed :read] @(:calls state)))
    (is (= [:seed :read] @(:calls source)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-reconcile-a-distinct-copy-after-lost-acknowledgement
  (doseq [boundary [:source :action]]
    (fixtures/bounded! #(fixtures/exercise! (partial exercise! boundary)))))

(comment (test-reconcile-a-distinct-copy-after-lost-acknowledgement))
