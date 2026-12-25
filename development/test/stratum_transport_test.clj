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
(ns stratum-transport-test
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.test :refer [deftest is testing]]
            [stratum.client :as client]
            [stratum.lifecycle :as lifecycle]
            [stratum.policy :as policy]
            [stratum.service :as service])
  (:import [java.io DataOutputStream]
           [java.net UnixDomainSocketAddress]
           [java.nio.channels Channels SocketChannel]
           [java.nio.charset StandardCharsets]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} tool
  "The stub must receive only this operator-supplied classpath."
  "/tool")

(def ^{:stratum 0} source
  "A body that cannot be mistaken for a host path."
  "(ns fixture)")

(def ^{:stratum 0} correction
  "The fake tool adds one newline so the test can distinguish check from fix."
  "(ns fixture)\n")

(defn- ^{:stratum 0} bytes-of [^String body]
  (.getBytes body StandardCharsets/UTF_8))

(defn- ^{:stratum 0} refused? [socket size data]
  (with-open [channel (SocketChannel/open (UnixDomainSocketAddress/of (str socket)))]
    (let [out (DataOutputStream. (Channels/newOutputStream channel))]
      (.writeInt out size)
      (.write out ^bytes data)
      (.shutdownOutput channel)
      (= -1 (.read (Channels/newInputStream channel))))))

(defn- ^{:stratum 0} ready! [bound exercise! _thread]
  (let [startup-ms 5000]
    (is (true? (deref bound startup-ms false)))
    (exercise!)))

(deftest ^{:stratum 0} test-client-bootstrap-failure-is-not-a-finding
  (let [socket "fixture.sock"
        failed {:exit 1 :out ""}
        finding (assoc failed :out "fixture.clj:1:2: SL003\n")]
    (is (= policy/tool-error (:exit (policy/checked-result socket failed))))
    (is (= finding (policy/checked-result socket finding)))
    (is (= failed (policy/checked-result nil failed)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-service! [socket exercise!]
  (let [bound (promise)
        signal! #(deliver bound true)]
    (lifecycle/with-worker! #(service/serve! socket tool signal!) (partial ready! bound exercise!))))

(defn- ^{:stratum 1} bad-frames [valid]
  (let [body (json/generate-string valid)
        broken-utf8 (byte-array [-1])
        malformed [(bytes-of "{") (bytes-of (str body "[]")) broken-utf8]
        oversized (inc (:stratum/max-frame-bytes @policy/settings))
        truncated (inc (alength ^bytes (bytes-of body)))]
    (concat (map #(vector % (byte-array 0)) [-1 0 oversized Integer/MAX_VALUE])
            [[truncated (bytes-of body)]]
            (map #(vector (alength ^bytes %) %) malformed))))

(defn- ^{:stratum 1} fake-tool [observed opts [_bb & argv]]
  (let [file (fs/file (:dir opts) (last argv))
        diagnostic "0.clj:1:2: SL003 private details\n"]
    (swap! observed conj [argv (keys (:env opts)) (slurp file)])
    (if (some #{policy/fix-flag} argv)
      (do (spit file correction) {:exit 0 :out ""})
      {:exit 1 :out diagnostic :err "private"})))

(defn- ^{:stratum 1} round-trip! [file invoke]
  (let [expected (str file ":1:2: SL003\n")]
    (is (= expected (with-out-str (is (= 1 (invoke [file]))))))
    (is (= source (slurp file)))
    (is (= 0 (invoke [policy/fix-flag file])))
    (is (= correction (slurp file)))))

(deftest ^{:stratum 1 :integration true} test-signal-and-source-race
  (fs/with-temp-dir [root {:prefix "st-"}]
    (let [file (str (fs/path root "scratch.clj"))
          sigkill 9
          killed (+ policy/signal-base sigkill)
          changed "(ns concurrent-edit)"
          args [policy/fix-flag file]]
      (spit file source)
      (is (= killed (client/status (constantly [killed [] nil]) args)))
      (is (= source (slurp file)))
      (doseq [[request fixed] [[[file] nil] [args [source]] [args [correction]]]]
        (spit file source)
        (letfn [(edit! [_] (spit file changed) [0 [] fixed])]
          (is (= policy/tool-error (client/status edit! request)))
          (is (= changed (slurp file))))))))

(deftest ^{:stratum 1 :integration true} test-batches-preserve-findings-and-stop-on-error
  (fs/with-temp-dir [root {:prefix "st-"}]
    (let [limit (:stratum/batch-files @policy/settings)
          files (mapv #(str (fs/path root (str % ".clj"))) (range (inc limit)))
          calls (atom [])
          fixed (vec (repeat (count files) correction))]
      (run! #(spit % source) files)
      (letfn [(fix! [[fix? bodies]]
                (swap! calls conj [fix? (count bodies)])
                [0 [] (mapv (constantly correction) bodies)])
              (fail-last [[_ bodies]] (when (= limit (count bodies)) [0 [] nil]))
              (find-first [[_ bodies]]
                (if (= limit (count bodies)) [1 [["0" "1" "1" "SL003"]] nil] [0 [] nil]))]
        (is (= 0 (client/status fix! (cons policy/fix-flag files))))
        (is (= [[true limit] [true 1]] @calls))
        (is (= fixed (mapv slurp files)))
        (is (= (str (first files) ":1:1: SL003\n") (with-out-str (is (= 1 (client/status find-first files))))))
        (is (= policy/tool-error (client/status fail-last files)))
        (letfn [(edit-prior! [[_ bodies]]
                  (when (< (count bodies) limit) (spit (first files) source))
                  [0 [] nil])]
          (is (= policy/tool-error (client/status edit-prior! files))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-broken-frames-do-not-poison-the-next-request
  (fs/with-temp-dir [root {:prefix "st-"}]
    (let [socket (str (fs/path root "s"))
          calls (atom 0)
          valid [false [source]]
          frames (bad-frames valid)]
      (letfn [(check-frames! []
                (doseq [[size data] frames]
                  (is (refused? socket size data))
                  (is (= [0 [] nil] (client/connect! socket valid)))))
              (record! [& _] (swap! calls inc) {:exit 0 :out ""})]
        (with-redefs [lifecycle/execute! record!]
          (with-service! socket check-frames!)))
      (is (= (count frames) @calls)))))

(deftest ^{:stratum 2 :integration true} test-only-source-and-coordinates-cross-the-socket
  (fs/with-temp-dir [root {:prefix "st-"}]
    (let [file (str (fs/path root "user input.clj"))
          socket (str (fs/path root "s"))
          invoke (partial client/status (partial client/connect! socket))
          observed (atom [])
          check (into ["-cp" tool] policy/entry)
          scratch "0.clj"]
      (spit file source)
      (with-redefs [lifecycle/execute! (partial fake-tool observed)]
        (with-service! socket (partial round-trip! file invoke)))
      (is (= [[(conj check scratch) ["HOME"] source]
              [(conj check policy/fix-flag scratch) ["HOME"] source]] @observed))
      (testing "given a closed socket → a warning-only hook still receives a tool error"
        (is (= policy/tool-error (invoke [file])))))))
