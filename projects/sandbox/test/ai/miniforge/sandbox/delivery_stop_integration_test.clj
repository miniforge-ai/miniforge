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
(ns ai.miniforge.sandbox.delivery-stop-integration-test
  (:require
   [ai.miniforge.sandbox-http.baseline :as baseline]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]
   [ai.miniforge.sandbox.baseline-fixtures :as fixtures]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stop! [service id]
  (let [actor {:tenant fx/tenant :session (:session fx/context) :principal fx/actor :caller "operator"
               :clock (constantly w/epoch) :read! (fn [op _] (when (= op id) :allow))
               :control! (fn [op _]
                           (when (= op id)
                             {:decision (random-uuid) :policy-revision 1
                              :project (get-in fx/context [:targets :project :id])}))}
        request {:path (str "/v1/operations/" id "/cancel") :key "stop-seeding"
                 :body {"version" "1.0" "arguments" {"operationRevision" 3}}}]
    (is (uuid? (cancel/request! service actor request)))
    (is (= :requested (cancel/state! service id)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check! [boundary service spec {:keys [acknowledge? calls]} events]
  (let [id (get-in spec [:binding :ticket :operation])
        armed (atom true)
        authorize! (fn [& args]
                     (when (compare-and-set! armed true false) (stop! service id))
                     (apply (:allowed? service) args))
        original (events)]
    (reset! acknowledge? true)
    (case boundary
      :missing (is (nil? (baseline/deliver! (dissoc service :capacity) spec)))
      :during (is (nil? (baseline/deliver! (assoc service :allowed? authorize!) spec)))
      :before (do (stop! service id) (is (nil? (baseline/deliver! service spec))))
      :after (do (is (= {:revision 1} (baseline/deliver! service spec)))
                 (stop! service id)
                 (is (nil? (baseline/verify! service spec)))))
    (is (= (if (= :after boundary) [:seed] []) @calls))
    (is (= original (events)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-stop-at-seeding
  (doseq [boundary [:before :during :after :missing]]
    (fixtures/exercise! (partial check! boundary))))
