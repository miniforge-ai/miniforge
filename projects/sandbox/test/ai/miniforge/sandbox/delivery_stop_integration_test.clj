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
   [ai.miniforge.sandbox.baseline-fixtures :as fixtures]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} check! [boundary service spec {:keys [acknowledge? calls]} events]
  (let [id (get-in spec [:binding :ticket :operation])
        armed (atom true)
        authorize! (fn [& args]
                     (when (compare-and-set! armed true false) (fixtures/stop! service id 3))
                     (apply (:allowed? service) args))
        original (events)]
    (reset! acknowledge? true)
    (case boundary
      :missing (is (nil? (baseline/deliver! (dissoc service :capacity) spec)))
      :during (is (nil? (baseline/deliver! (assoc service :allowed? authorize!) spec)))
      :before (do (fixtures/stop! service id 3) (is (nil? (baseline/deliver! service spec))))
      :after (do (is (= {:revision 1} (baseline/deliver! service spec)))
                 (fixtures/stop! service id 3)
                 (is (nil? (baseline/verify! service spec)))))
    (is (= (if (= :after boundary) [:seed] []) @calls))
    (is (= original (events)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-stop-at-seeding
  (doseq [boundary [:before :during :after :missing]]
    (fixtures/exercise! (partial check! boundary))))
