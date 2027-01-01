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
(ns ai.miniforge.sandbox.baseline-integration-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.sandbox-http.baseline :as baseline]
   [ai.miniforge.sandbox-http.orders-access :as access]
   [ai.miniforge.sandbox.baseline-fixtures :as fixtures]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} withdraw! [service spec {:keys [permission]} _]
  (let [acquired env/initial-acquisition
        observe! (fn [& args]
                   (let [answer (apply acquired args)]
                     (reset! permission false)
                     answer))]
    (is (some? (access/current! service spec :read)))
    (with-redefs [env/initial-acquisition observe!]
      (is (false? (some? (access/current! service spec :read))))
      (is (false? @permission)))))

(defn- ^{:stratum 0} invalid! [{:keys [fence] :as service} spec]
  (.unlock fence)
  (try
    (is (nil? (baseline/deliver! service spec)))
    (finally (.lock fence)))
  (let [asked (atom false)
        interrupted (assoc service :live! (fn [id]
                                            (let [live ((:live! service) id)]
                                              (.unlock fence)
                                              live))
                           :allowed? (fn [& _] (reset! asked true)))]
    (try
      (is (nil? (baseline/deliver! interrupted spec)))
      (is (false? @asked))
      (finally
        (when-not (.isHeldByCurrentThread fence) (.lock fence)))))
  (doseq [bad [(assoc spec :pod (str (random-uuid))) (assoc-in spec [:binding :lease :lease/generation] 2)
               (assoc-in spec [:credential-pin :verifier] (apply str (repeat 64 "0")))
               (update spec :credential-pin dissoc :inode) (assoc spec :timeout-ms 0)
               (assoc spec :timeout-ms 15001) (assoc spec :plan {})]]
    (is (nil? (baseline/deliver! service bad))))
  (doseq [bad [(dissoc service :installation)
               (assoc-in service [:installation :custody] nil)
               (assoc-in service [:installation :expected] (:expected (:store service)))
               (assoc service :allowed? (constantly false))
               (assoc service :live! (comp #(assoc-in % [:context :session] (random-uuid)) (:live! service)))
               (assoc-in service [:ports :clock] (constantly (.plusSeconds w/epoch 119)))]]
    (is (nil? (baseline/deliver! bad spec)))))

(defn- ^{:stratum 0} deliver! [service spec {:keys [calls permission refuse-reply?]}]
  (is (empty? @calls))
  (is (nil? (baseline/deliver! service spec)))
  (is (nil? (baseline/deliver! service spec)))
  (is (= [:seed] @calls))
  (reset! refuse-reply? true)
  (is (nil? (baseline/verify! service spec)))
  (is (nil? (baseline/verify! service spec)))
  (is (= [:seed :read] @calls))
  (reset! refuse-reply? false)
  (reset! permission true)
  (is (= 1 (:ledger/revision (baseline/verify! service spec))))
  (let [id (get-in spec [:binding :grant-id])
        directory (get-in service [:ports :directory])]
    (is (not (anomaly/anomaly? (grant/revoke-stored! directory id :revocation/operator w/epoch))))
    (is (nil? (baseline/verify! service spec)))
    (is (= [:seed :read :read] @calls))))

(defn- ^{:stratum 0} confirmed! [service spec {:keys [calls acknowledge?]} _]
  (let [received (atom [])
        original env/exec-on-workload!
        bound! (fn [controller acting lease command pod until]
                 (is (<= (alength (.getBytes ^String (:exec/stdin command) "UTF-8")) 509))
                 (swap! received conj [pod until (:exec/timeout-ms command)])
                 (original controller acting lease command pod until))
        expected [(:pod spec) (.plusSeconds w/epoch 120) (:timeout-ms spec)]]
    (reset! acknowledge? true)
    (with-redefs [env/exec! (fn [& _] (is false "ordinary execution must not receive private input"))
                  env/exec-on-workload! bound!]
      (is (nil? (baseline/verify! service spec)))
      (is (= {:revision 1} (baseline/deliver! service spec)))
      (is (nil? (baseline/deliver! service spec)))
      (is (= [:seed] @calls))
      (is (= 1 (:ledger/revision (baseline/verify! service spec))))
      (is (= [:seed :read] @calls))
      (is (= [expected expected] @received)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reconcile! [service spec state _]
  (invalid! service spec)
  (deliver! service spec state))

(deftest ^{:stratum 1} test-withdraw-while-checking-the-workload
  (fixtures/exercise! withdraw!))

(deftest ^{:stratum 1} test-confirm-after-one-acknowledged-seed
  (fixtures/exercise! confirmed!))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-reconcile-without-repeating-a-seed
  (fixtures/exercise! reconcile!))

(comment (test-reconcile-without-repeating-a-seed))
