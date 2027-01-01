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
(ns ai.miniforge.agent-environment-kubernetes.boundary.process
  "Awaiting one started command with a deadline over the whole call: until
   it exits and both output streams are read to their end, each kept to a
   byte limit. A call that ends any other way has its process tree stopped.
   The outcome is data for the caller to translate."
  (:require
   [ai.miniforge.subprocess.interface :as subprocess]
   [slingshot.slingshot :refer [throw+ try+]])
  (:import
   (java.io IOException)
   (java.nio.charset StandardCharsets)
   (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} nanos-per-ms 1000000)

(defn- ^{:stratum 0} left-ns [deadline] (max 0 (- deadline (System/nanoTime))))

(defn- ^{:stratum 0} drained-within?
  "True when the drain reached end-of-stream within `ms`."
  [handle ms]
  (not= ::pending (deref (:future handle) ms ::pending)))

(defn- ^{:stratum 0} fed!
  "Write `stdin` to the process on a daemon thread, then close it, so a
   command that never reads its input cannot hold the caller past the
   deadline. A process gone before it reads is not an error here."
  [^Process process stdin deadline]
  (doto (Thread. ^Runnable (fn []
                             (try+
                               (with-open [in (.getOutputStream process)]
                                 (when (or (nil? deadline) (< (System/nanoTime) deadline))
                                   (.write in (.getBytes (str stdin) StandardCharsets/UTF_8))))
                               (catch IOException _ nil))))
    (.setDaemon true)
    (.start)))

(defn- ^{:stratum 0} release! [^Process process payload deadline err]
  ;; One write into the new, empty stdin pipe. The acknowledgement and
  ;; payload together must fit even the POSIX minimum atomic pipe write.
  ;; No private writer can remain active during termination grace.
  (let [frame (.getBytes (str "ok\n" payload) StandardCharsets/UTF_8)
        pipe-min 512]
    (with-open [in (.getOutputStream process)]
      (cond
        (or (> (alength frame) pipe-min) (.isInterrupted (Thread/currentThread))) :unconfirmed
        (>= (System/nanoTime) deadline) :unconfirmed
        (subprocess/overflowed? err) :overflowed
        :else (do (.write in frame) (.flush in) true)))))

(defn- ^{:stratum 0} stopped
  "Stop the process tree and its drains, set the caller's interrupt again
   when that is how the call ended (catching it cleared the flag), and
   report `ended`."
  [process drains grace-ms ended]
  (subprocess/stop-tree! process grace-ms)
  (run! subprocess/cancel-drain! drains)
  (when (= :interrupted ended) (.interrupt (Thread/currentThread)))
  {:outcome ended})

(defn- ^{:stratum 0} overflow-kept
  "`ended`, or `:overflowed` when a stream already passed its limit: the
   stop that overflow started can outlast the deadline, and the call must
   still report the overflow. An interrupt is never overridden."
  [ended drains]
  (if (and (not= :interrupted ended) (some subprocess/overflowed? drains)) :overflowed ended))

(defn- ^{:stratum 0} exited
  "An exited call's result, or `:overflowed` when either stream passed its
   limit, at which point the drain had already stopped the process."
  [^Process process [out err]]
  (if (some subprocess/overflowed? [out err])
    {:outcome :overflowed}
    {:outcome :exited
     :exit (.exitValue process)
     :out (subprocess/drained-text out)
     :err (subprocess/drained-text err)}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} deadline-after [ms] (+ (System/nanoTime) (* nanos-per-ms ms)))

(defn- ^{:stratum 1} input! [^Process process {:keys [confirm! supply!]} deadline err]
  ;; Consume the marker from this connection before the final identity read.
  ;; The remote command waits for the acknowledgement before starting.
  (try+
    (let [out (.getInputStream process)]
      (loop []
        (cond
          (subprocess/overflowed? err) :overflowed
          (or (not (.isAlive process)) (zero? (left-ns deadline))) :unconfirmed
          (zero? (.available out)) (do (Thread/sleep 2) (recur))
          (not= 33 (.read out)) :unconfirmed
          (subprocess/overflowed? err) :overflowed
          (not (true? (confirm!))) :unconfirmed
          (subprocess/overflowed? err) :overflowed
          (or (zero? (left-ns deadline)) (.isInterrupted (Thread/currentThread))) :unconfirmed
          :else (release! process (supply!) deadline err))))
    (catch InterruptedException _ :interrupted)
    (catch Object _
      (let [cause (:throwable &throw-context)]
        (if (instance? Error cause)
          (do (stopped process [err] 0 :unconfirmed) (throw+))
          :unconfirmed)))))

(defn- ^{:stratum 1} ending
  "How the call ended by `deadline`: `:exited` once the process exited and
   both streams were read to their end, `:timed-out` when either is still
   open then, `:interrupted` when the calling thread was."
  [^Process process drains deadline]
  (try+
    (cond
      (not (.waitFor process (left-ns deadline) TimeUnit/NANOSECONDS)) :timed-out
      (every? #(drained-within? % (quot (left-ns deadline) nanos-per-ms)) drains) :exited
      :else :timed-out)
    (catch InterruptedException _ :interrupted)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} awaited
  "Feed `stdin` to the started `process` and await it under `:deadline-ms`,
   capped by the optional absolute `:deadline-nanos` from before startup,
   keeping at most `:max-bytes` of each stream: `{:outcome :exited :exit n
   :out s :err s}`, or `{:outcome o}` for `:timed-out`, `:overflowed` or
   `:interrupted`. Guarded input requires the marker and a successful
   identity check, otherwise the outcome is `:unconfirmed`. Every outcome but `:exited` has stopped the process tree,
   giving it `:grace-ms` per signal."
  [^Process process stdin {:keys [deadline-ms deadline-nanos max-bytes grace-ms]}]
  (let [relative (deadline-after deadline-ms)
        deadline (min relative (or deadline-nanos relative))
        limits {:max-bytes max-bytes :on-overflow #(subprocess/stop-tree! process grace-ms)}
        ;; Diagnostics can fill a pipe before the marker arrives on stdout.
        err (subprocess/drain-stream (.getErrorStream process) limits)
        guarded? (map? stdin)
        input (cond
                (zero? (left-ns deadline)) :timed-out
                guarded? (input! process stdin deadline err)
                :else stdin)]
    (if (keyword? input)
      (stopped process [err] grace-ms (overflow-kept input [err]))
      (let [drains [(subprocess/drain-stream (.getInputStream process) limits) err]
            _ (when-not guarded? (fed! process input (when deadline-nanos deadline)))
            ended (overflow-kept (ending process drains deadline) drains)]
        (if (= :exited ended)
          (exited process drains)
          (stopped process drains grace-ms ended))))))
