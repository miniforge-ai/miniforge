;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.ledger-store.write-probe-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.ledger-store.write-probe :as probe]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-probe-requires-a-newer-acknowledged-revision
  (let [down (anomaly/anomaly :unavailable "write refused" {})
        key [:fixture]
        seen (atom [])
        before (atom ledger/absent)
        after (atom {:ledger/revision 7})
        store (reify ledger/LedgerStore
                (read-entry [_ probe-key] (swap! seen conj [probe-key]) @before)
                (write-entry! [_ probe-key revision entry]
                  (swap! seen conj [probe-key revision entry])
                  @after)
                (entries [_] []))]
    (is (true? (probe/check! store key)))
    (is (= [[key] [key nil {}]] @seen))
    (reset! before {:ledger/entry {} :ledger/revision 2})
    (is (true? (probe/check! store key)))
    (reset! after {:ledger/revision 2})
    (is (false? (probe/check! store key)))
    (reset! after down)
    (is (= down (probe/check! store key)))))

(comment
  (test-probe-requires-a-newer-acknowledged-revision))
