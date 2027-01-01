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
(ns ai.miniforge.sandbox.orders-reset-integration-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.sandbox-data.interface.reset :as data]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]
   [ai.miniforge.sandbox-http.baseline :as baseline]
   [ai.miniforge.sandbox-http.orders-reset :as reset]
   [ai.miniforge.sandbox.baseline-fixtures :as fixtures]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} confirmed [spec]
  (let [ticket (get-in spec [:binding :ticket])]
    {:ticket (assoc ticket :operation (random-uuid) :attempt (random-uuid)
                    :intent-digest (apply str (repeat 64 "e")))
     :revision 1 :confirm true}))

(defn- ^{:stratum 0} stop-between! [service spec request]
  (doseq [id [(get-in request [:ticket :operation]) (get-in spec [:binding :ticket :operation])]
          stop [:allowed? :quiesced?]]
    (let [calls (atom [])
          record (fn [k] (fn [& _] (swap! calls conj k) true))
          subject (assoc service :allowed? (record :allowed?) :quiesced? (record :quiesced?)
                         :reset-authorized? (record :approved?))
          state! (fn [_ op] (if (and (= id op) (some #{stop} @calls)) :requested :clear))]
      (with-redefs [cancel/state! state!]
        (is (nil? (reset/submit! subject spec request)))
        (is (= (if (= stop :allowed?) [:allowed?] [:allowed? :quiesced?]) @calls))))))

(defn- ^{:stratum 0} deny! [subject spec request]
  (let [submit! #(reset/submit! subject spec %)]
    (let [fence (:fence subject)
          called (atom false)
          lost (assoc subject :allowed? (fn [& _] (.unlock fence) true)
                      :quiesced? (fn [& _] (reset! called true) true))]
      (try
        (is (nil? (reset/submit! lost spec request)))
        (is (false? @called))
        (finally (when-not (.isHeldByCurrentThread fence) (.lock fence)))))
    (is (nil? (submit! (assoc request :revision 2))))
    (is (nil? (submit! (assoc request :confirm false))))
    (is (nil? (submit! (assoc-in request [:ticket :session] (random-uuid)))))
    (is (nil? (submit! (assoc-in request [:ticket :operation] (get-in spec [:binding :ticket :operation])))))
    (is (nil? (reset/submit! (assoc subject :quiesced? (constantly false)) spec request)))
    (is (nil? (reset/submit! (assoc subject :reset-authorized? (constantly false)) spec request)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} lost! [service spec {:keys [acknowledge? calls data]} _]
  (let [request (confirmed spec)
        current? (atom true)
        counter (java.util.concurrent.atomic.AtomicLong. 1)
        owns? (fn [r b] (and @current? (= request r) (= (:binding spec) b)))
        subject (assoc service :authority-revision counter :revision 1
                       :quiesced? owns? :reset-authorized? owns?)
        confirm! #(reset/reconcile! (assoc subject :revision (.get counter)) spec request)]
    (reset! acknowledge? true)
    (is (= {:revision 1} (baseline/deliver! service spec)))
    (let [original (:orders @data)]
      (is (seq original))
      (swap! data assoc :orders [])
      (is (empty? (:orders @data)))
      (reset! acknowledge? false)
      (deny! subject spec request)
      (is (nil? (reset/submit! (dissoc subject :authority-revision) spec request)))
      (is (nil? (reset/submit! (dissoc subject :revision) spec request)))
      (stop-between! subject spec request)
      (is (= [:seed] @calls))
      (is (nil? (reset/submit! subject spec request)))
      (is (nil? (reset/submit! subject spec request)))
      (is (= [:seed :reset] @calls))
      (is (= original (:orders @data)))
      (.incrementAndGet counter)
      (reset! current? false)
      (is (nil? (confirm!)))
      (.incrementAndGet counter)
      (reset! current? true)
      (is (nil? (reset/reconcile! subject spec request)))
      (is (= 2 (:ledger/revision (confirm!))))
      (is (= 2 (:ledger/revision (confirm!))))
      (is (= original (:orders @data)))
      (is (= [:seed :reset :read :read] @calls)))))

(defn- ^{:stratum 1} stopped! [service spec {:keys [acknowledge? calls]} _]
  (let [request (assoc-in (confirmed spec) [:ticket :operation] (fixtures/action! service spec :reset))
        subject (assoc service :authority-revision (java.util.concurrent.atomic.AtomicLong. 1) :revision 1
                       :quiesced? (constantly true) :reset-authorized? (constantly true))]
    (reset! acknowledge? true)
    (is (= {:revision 1} (baseline/deliver! service spec)))
    (fixtures/stop! service (get-in request [:ticket :operation]) 1)
    (is (nil? (reset/submit! subject spec request)))
    (is (= [:seed] @calls))))

(defn- ^{:stratum 1} change-at-handoff! [service spec {:keys [acknowledge? calls]} _]
  (let [request (confirmed spec)
        phase (atom :preparing)
        revision (java.util.concurrent.atomic.AtomicLong. 1)
        submit! data/submit!
        inspect! env/initial-acquisition
        handoff! (fn [ports r plan send!]
                   (submit! ports r plan (fn [args] (reset! phase :handoff) (send! args))))
        observe! (fn [& args]
                   (let [result (apply inspect! args)]
                     (compare-and-set! phase :handoff :final)
                     result))
        approve! (fn [_ _]
                   (when (= :final @phase)
                     (.incrementAndGet revision)
                     (reset! phase :writing))
                   true)
        subject (assoc service :authority-revision revision :revision 1
                       :quiesced? (fn [_ _] (not= :writing @phase)) :reset-authorized? approve!)]
    (reset! acknowledge? true)
    (is (= {:revision 1} (baseline/deliver! service spec)))
    (with-redefs [data/submit! handoff! env/initial-acquisition observe!]
      (is (nil? (reset/submit! subject spec request))))
    (is (= :writing @phase))
    (is (= [:seed] @calls))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-writers-resume-in-final-approval
  (fixtures/exercise! change-at-handoff!))

(deftest ^{:stratum 2} test-stop-the-distinct-reset-before-dispatch
  (fixtures/exercise! stopped!))

(deftest ^{:stratum 2} test-require-confirmation-and-recover-by-read
  (fixtures/bounded! #(fixtures/exercise! lost!)))

(comment (test-require-confirmation-and-recover-by-read))
