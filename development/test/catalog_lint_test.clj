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
(ns catalog-lint-test
  (:require [babashka.fs :as fs]
            [catalog-lint :as lint]
            [clojure.test :refer [deftest is]])
  (:import [java.io DataOutputStream]
           [java.net UnixDomainSocketAddress]
           [java.nio.channels Channels SocketChannel]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} command
  ["-Sdeps" (pr-str {:deps {'io.github.miniforge-ai/stratum-lint
                            {:git/sha lint/pin :deps/root "clojure"}}}) "-m" "stratum-lint.interface"])

(defn ^{:stratum 0} frame-refused? [socket size data]
  (with-open [channel (SocketChannel/open (UnixDomainSocketAddress/of (str socket)))]
    (let [out (DataOutputStream. (Channels/newOutputStream channel))]
      (.writeInt out size)
      (.write out ^bytes data)
      (.shutdownOutput channel)
      (= -1 (.read (Channels/newInputStream channel))))))

(deftest ^{:stratum 0} deadline-and-shutdown-reap-a-running-tool
  (when (fs/executable? "/bin/sh")
    (doseq [mode [:deadline :shutdown]]
      (fs/with-temp-dir [root {:prefix "reap-"}]
        (let [socket (str (fs/path root "s"))
              record (str (fs/path root "pids"))
              execute lint/execute!
              fixture (fn [opts & _]
                        (execute opts "/bin/sh" "-c"
                                 "/bin/sleep 30 & pid=$!; echo $$ $pid > \"$1\"; wait $pid" "fixture" record))
              client (promise)
              request #(try (lint/connect! socket [false ["body"]]) (catch Exception _ :closed))]
          (with-redefs [lint/execute! fixture lint/deadline-ms (if (= mode :deadline) 1500 30000)]
            (lint/serve! socket "/tool"
                         (fn []
                           (deliver client (future (request)))
                           (dotimes [_ 200] (when-not (fs/exists? record) (Thread/sleep 10)))
                           (is (fs/exists? record))
                           (when (= mode :deadline)
                             (is (= :closed (deref @client 5000 :stalled)))))))
          (is (= :closed (deref @client 2000 :stalled)))
          (let [pids (mapv parse-long (re-seq #"\d+" (slurp record)))]
            (is (= 2 (count pids)))
            (doseq [pid pids]
              (is (not (.isPresent (java.lang.ProcessHandle/of pid)))))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} bounded-contents-only
  (doseq [request [[true []] ["--fix" ["x"]] [true [{"path" "/etc/passwd"}]]
                   [true ["x"] "file"] [false (vec (repeat 65 ""))]]]
    (is (thrown? Exception (lint/inspect! "unused" request))))
  (is (thrown? Exception (lint/run-client! (constantly [0 [] nil]) (assoc command 1 "{}"))))
  (is (thrown? Exception (lint/run-client! (constantly nil) command)))
  (is (thrown? Exception (lint/run-client! (constantly [2 [] nil]) command))))

(deftest ^{:stratum 1} broken-frames-never-reach-the-tool-or-block-the-next-request
  (fs/with-temp-dir [root {:prefix "wire-"}]
    (let [socket (str (fs/path root "s"))
          calls (atom 0)
          valid "[false,[\"x\"]]"
          raw #(.getBytes ^String % "UTF-8")
          invalid [(raw "{") (raw (str valid "[]"))
                   (byte-array (concat (raw "[false,[\"") [-1] (raw "\"]]")))]
          frames (concat (map #(vector % (byte-array 0)) [-1 0 4194305 Integer/MAX_VALUE])
                         [[100 (raw valid)]]
                         (map #(vector (alength ^bytes %) %) invalid))]
      (with-redefs [lint/execute! (fn [& _] (swap! calls inc) {:exit 0 :out ""})]
        (lint/serve! socket "/unused"
                     (fn []
                       (doseq [[size data] frames]
                         (is (frame-refused? socket size data))
                         (is (= [0 [] nil] (lint/connect! socket [false ["x"]])))))))
      (is (= (count frames) @calls)))))

(deftest ^{:stratum 1} worker-round-trip
  (fs/with-temp-dir [root {:prefix "lint-"}]
    (let [file (str (fs/path root "user.clj"))
          socket (str (fs/path root "s"))
          invoke (partial lint/run-client! (partial lint/connect! socket))
          observed (atom [])
          run-tool (fn [opts _bb & argv]
                     (let [basename (last argv)
                           copy (str (fs/path (:dir opts) basename))]
                       (swap! observed conj [argv (keys (:env opts)) (slurp copy)])
                       (if (= "--fix" (nth argv 4))
                         (do (spit copy "fixed") {:exit 0 :out ""})
                         {:exit 1 :out "0.clj:1:2: SL003 private details\n" :err "private"})))]
      (spit file "input")
      (with-redefs [lint/execute! run-tool]
        (lint/serve! socket "/tool"
                     (fn []
                       (is (thrown? Exception (lint/connect! socket [false []])))
                       (is (= (str file ":1:2: SL003\n") (with-out-str (is (= 1 (invoke (conj command file)))))))
                       (is (= "input" (slurp file)))
                       (is (= 0 (invoke (conj command "--fix" file))))
                       (is (= "fixed" (slurp file))))))
      (is (= [[["-cp" "/tool" "-m" "stratum-lint.interface" "0.clj"] ["HOME"] "input"]
              [["-cp" "/tool" "-m" "stratum-lint.interface" "--fix" "0.clj"] ["HOME"] "input"]]
             @observed))
      (is (thrown? Exception (invoke (conj command file))))
      (is (= 2 (lint/client-status #(invoke (conj command file))))))))

(deftest ^{:stratum 1} only-lint-findings-return-one
  (let [status (fn [reply]
                 (lint/client-status #(lint/run-client! (constantly reply) (conj command "bb.edn"))))]
    (is (= 0 (status [0 [] nil])))
    (is (= "bb.edn:2:4: SL003\n" (with-out-str (is (= 1 (status [1 [["0" "2" "4" "SL003"]] nil]))))))
    (doseq [bad [nil [0] [0 [] nil "extra"] [0 nil nil] [1 [] nil] [1 [["0" "2" "4" "oops"]] nil] [2 [] nil]]]
      (is (= 2 (status bad))))))

(deftest ^{:stratum 1} large-checks-keep-findings-and-fail-closed
  (fs/with-temp-dir [root {:prefix "batches-"}]
    (let [files (mapv #(str (fs/path root (str % ".clj"))) (range 65))
          calls (atom [])
          run (fn [fix? exchange]
                (lint/client-status
                  #(lint/run-client! exchange (into (cond-> command fix? (conj "--fix")) files))))]
      (doseq [[n f] (map-indexed vector files)] (spit f (str n)))
      (is (= 0 (run true (fn [[fix? contents]]
                           (swap! calls conj [fix? (count contents)])
                           [0 [] (mapv #(str "fixed" %) contents)]))))
      (is (= [[true 64] [true 1]] @calls))
      (is (= (map #(str "fixed" %) (range 65)) (map slurp files)))
      (doseq [size [64 1]]
        (is (= (str (if (= size 1) (last files) (first files)) ":1:1: SL003\n")
               (with-out-str
                 (is (= 1 (run false (fn [[_ bodies]]
                                      (if (= size (count bodies))
                                        [1 [["0" "1" "1" "SL003"]] nil] [0 [] nil])))))))))
      (is (= 2 (run false (fn [[_ bodies]] (when (= 64 (count bodies)) [0 [] nil]))))))))
