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
(ns ai.miniforge.subprocess.termination-test
  (:require
   [ai.miniforge.subprocess.interface :as sut]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io ByteArrayInputStream ByteArrayOutputStream)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} grace-ms
  "Any positive grace: the stand-in exits at once on its first signal."
  1000)

(defn- ^{:stratum 0} stand-in
  "A Process with no native handle that exits when first signalled,
   recording each signal in `signals`."
  [signals]
  (let [stopped (atom false)]
    (proxy [Process] []
      (getOutputStream [] (ByteArrayOutputStream.))
      (getInputStream [] (ByteArrayInputStream. (byte-array 0)))
      (getErrorStream [] (ByteArrayInputStream. (byte-array 0)))
      (waitFor ([] 0) ([_timeout _unit] @stopped))
      (exitValue [] (if @stopped 0 (throw (IllegalThreadStateException.))))
      (isAlive [] (not @stopped))
      (destroy [] (swap! signals conj :term) (reset! stopped true))
      (destroyForcibly [] (swap! signals conj :kill) (reset! stopped true) this))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-process-without-a-native-handle-is-stopped
  (let [signals (atom [])]
    (testing "given no descendants to list → it is signalled directly and reported stopped"
      (is (true? (sut/stop-tree! (stand-in signals) grace-ms)))
      (is (= :term (first @signals))))))
