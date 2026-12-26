;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.dag-executor.oci-output-fixtures
  (:require [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as runtime]
            [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci]
            [ai.miniforge.dag-executor.protocols.impl.runtime.process :as capture]
            [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} timeout-ms 1500)

(def ^{:stratum 0} latency-ceiling-ms 10000)

(def ^{:stratum 0 :private true} nanos-per-ms 1000000)

(def ^{:stratum 0 :private true} fixture-shell "/bin/sh")

(def ^{:stratum 0} plain-argv ["-c" "printf 'out\\n'; printf 'err\\n' >&2; exit 3"])

(def ^{:stratum 0 :private true} orphan-script
  "Retain a descendant beyond the latency ceiling without relying on JVM pipe-reaper scheduling."
  "sleep 15 & printf '%s' \"$!\" > \"$1\"; printf 'out\\n'; printf 'err\\n' >&2; exit 3")

(defn- ^{:stratum 0} stop-descendant! [pid-file]
  (when (fs/exists? pid-file)
    (some-> (java.lang.ProcessHandle/of (parse-long (slurp (str pid-file))))
            ^java.lang.ProcessHandle (.orElse nil) (.destroyForcibly))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stalled-drain! [drain! handles stream options]
  (let [captured (drain! stream options)]
    ;; The fixed short-lived command completes first, making dropped-output faults deterministic.
    (swap! handles conj captured)
    (assert (not= ::timeout (deref (:future captured) timeout-ms ::timeout)))
    (let [handle (assoc captured :future (future @(promise)))]
      (swap! handles conj handle)
      handle)))

(defn ^{:stratum 1} runners []
  (let [descriptor (runtime/make-descriptor {:executable fixture-shell})]
    [(fn [argv] (apply oci/run-runtime-timed timeout-ms descriptor argv))
     (fn [argv] (oci/run-runtime-process-timed timeout-ms descriptor argv))]))

(defn ^{:stratum 1} orphan-call! [directory run]
  (let [pid-file (fs/path directory "descendant")
        argv ["-c" orphan-script "oci-output-fixture" (str pid-file)]
        start (System/nanoTime)]
    (try
      (let [reply (run argv)]
        {:reply reply :elapsed-ms (/ (- (System/nanoTime) start) nanos-per-ms)})
      (finally (stop-descendant! pid-file)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} stalled-call!
  "RUN `plain-argv` with every drain stalled once it has read the
   command's output, the blocking drains and a strict call's polling
   drains (`capture/drain-until-exit`) alike."
  [run]
  (let [handles    (atom [])
        drain!     (partial stalled-drain! capture/drain-stream handles)
        until-exit capture/drain-until-exit
        poll!      (fn [stream exited? options]
                     (stalled-drain! (fn [s o] (until-exit s exited? o)) handles stream options))]
    (try
      (with-redefs [capture/drain-stream     drain!
                    capture/drain-until-exit poll!]
        (run plain-argv))
      (finally (run! capture/cancel-drain! @handles)))))

(comment timeout-ms)
