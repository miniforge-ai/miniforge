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
(ns ai.miniforge.sandbox-lifecycle.replay-test
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.cursor :as cursor]
   [ai.miniforge.sandbox-lifecycle.cursor-test :refer [context]]
   [ai.miniforge.sandbox-lifecycle.replay :as replay]
   [ai.miniforge.sandbox-lifecycle.window :as window]
   [ai.miniforge.sandbox-lifecycle.window-test :as fixture]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} recover-after-expiry
  (let [custody (signing/memory-custody)
        logged (reduce window/append fixture/stream fixture/history)
        swept (window/expire logged fixture/expiry fixture/release)
        added (fixture/next-event 6)
        after (window/append swept added)
        page #(replay/page custody context %1 %2 fixture/allow)
        snap (replay/snapshot custody context swept {:state "failed"} fixture/allow)
        token (:cursor snap)]
    (is (= 5 (:position snap)))
    (is (= "failed" (:state snap)))
    (is (= {:events [] :nextCursor token} (page swept token)))
    (is (= token (:nextCursor (page logged nil))))
    (is (= [added] (:events (page after token))))
    (is (= {:expired 6} (page after (cursor/issue custody context 4))))
    (is (= :invalid (page after (cursor/issue custody context 7))))
    (is (= :invalid (page after "")))
    (is (= :invalid (page after false)))
    (is (= :forbidden (replay/page custody context logged "bad" (constantly false))))
    (is (= :forbidden (replay/page custody context logged nil #(not= 4 (get % "position")))))
    (is (= :forbidden (replay/snapshot custody context swept {:state "failed"} #(not (:state %)))))
    (let [other (assoc-in context [:stream "operationId"] (str (random-uuid)))]
      (is (= :forbidden (replay/page custody other logged nil fixture/allow)))
      (is (= :forbidden (replay/snapshot custody other logged {:state "failed"} fixture/allow))))))

(deftest ^{:stratum 0} reject-untrusted-bindings
  (let [custody (signing/memory-custody)]
    (doseq [invalid [(sorted-map "caller" "local")
                     (assoc context :stream (sorted-map :version "1.0"))
                     (into (sorted-map) context)
                     (update context :stream #(into (sorted-map) %))]]
      (is (nil? (cursor/issue custody invalid 1))))))

(deftest ^{:stratum 0} reauthorize-complete-pages
  (let [custody (signing/memory-custody)
        events (mapv fixture/next-event (range 1 102))
        state (reduce window/append fixture/stream events)
        first-page (replay/page custody context state nil fixture/allow)
        token (:nextCursor first-page)
        last-page (replay/page custody context state token fixture/allow)]
    (is (= (subvec events 0 100) (:events first-page)))
    (is (= 100 (cursor/verify custody context token)))
    (is (= :forbidden (replay/page custody context state token (constantly false))))
    (is (= :forbidden (replay/page custody context state token #(not= 101 (get % "position")))))
    (is (= [(peek events)] (:events last-page)))
    (is (= 101 (cursor/verify custody context (:nextCursor last-page))))))

(deftest ^{:stratum 0} authorize-derived-fields
  (let [custody (signing/memory-custody)
        state (reduce window/append fixture/stream fixture/history)
        hide (fn [field] #(not (contains? % field)))]
    (doseq [field [:operationId :operationRevision :eventsUrl :position :cursor :state]]
      (is (= :forbidden (replay/snapshot custody context state {:state "failed"} (hide field)))))
    (is (= :forbidden (replay/page custody context state nil (hide :nextCursor))))))

(deftest ^{:stratum 0} test-refuse-before-shrinking-a-restricted-page
  (let [long-ref (apply str (repeat 256 "a"))
        event #(-> (fixture/next-event %)
                   (assoc "producer" long-ref "sourceEnvironmentId" "source" "environmentId" "destination")
                   (assoc-in ["payload" "from"] long-ref) (assoc-in ["payload" "to"] long-ref))
        state (reduce window/append fixture/stream (map event [1 2]))
        read! #(replay/page (signing/memory-custody) context state nil % 2048)]
    (is (= 1 (count (:events (read! fixture/allow)))))
    (is (= :forbidden (read! #(not= {:action :sandbox/discover :environmentId "source"} %))))
    (is (= :forbidden (read! #(not= 2 (count (:events %))))))))
