;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.anchored-probe-fixtures
  (:require [ai.miniforge.file-durability.boundary.anchored-probe :as anchor]
            [ai.miniforge.file-durability.anchored-probe-test-fixtures :as data]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [ai.miniforge.file-durability.boundary.local-store :as store]
            [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.native-runtime-fixtures :as native]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.runtime-peer-fixtures :as runtime]
            [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private startup-timeout-ms
  "Allow a cold runtime plus the peer fixture's twenty-second lock handshake."
  35000)

(def ^{:stratum 0} ^:private shutdown-timeout-ms
  "Allow the known native snapshot to report death after forced shutdown."
  5000)

(def ^{:stratum 0} ^:private receipt-timeout-ms
  "Refuse the deliberately unresponsive receipt fixture, without timing its startup."
  30)

(def ^{:stratum 0} ^:private root-name
  "The replaceable path is separate from the fixture's protected parent."
  "candidate-root-λ")

(def ^{:stratum 0} ^:private displaced-name
  "Keep the original directory linked while proving the native cwd stays on it."
  "retained-root")

(def ^{:stratum 0} ^:private idle-program
  "Outlive the receipt budget; the cleanup assertion must confirm native death."
  "sleep 60")

(def ^{:stratum 0} ^:private reporting-program
  "Send the expected receipt, take the proceed byte, then exit with the chosen status."
  "print qq{$ARGV[0] $ARGV[1]\\n}; close(STDOUT); sysread(STDIN, my $byte, 1); exit $ARGV[2];")

(def ^{:stratum 0} ^:private relative-entry
  "The hot-start barrier lives only on the project test classpath."
  "ai.miniforge.file-durability.relative-publication-fixtures")

(defn ^{:stratum 0} substitute! [root retained]
  (fs/move root retained)
  (durability/prepare-protected-directory! (fs/file root)))

(defn ^{:stratum 0} check! [{:probe/keys [root expected peer]} limits]
  (anchor/check! root expected peer runtime/limits limits))

(defn ^{:stratum 0} qualify-profile! [profile {:probe/keys [root expected peer]} limits]
  (anchor/qualify! profile root expected peer runtime/limits limits))

(defn ^{:stratum 0} profile-supported? [{:probe/keys [root]}]
  (boolean
   (when-let [observe (get store/observers [data/profile (System/getProperty "os.name")])]
     (observe root))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} qualify! [context limits]
  (qualify-profile! data/profile context limits))

(def ^{:stratum 1} budget
  "Cold process compilation and the full bidirectional handshake share one deadline."
  (data/budget startup-timeout-ms shutdown-timeout-ms))

(def ^{:stratum 1} short-budget
  "A missing receipt must time out without leaving the owned native worker alive."
  (data/budget receipt-timeout-ms shutdown-timeout-ms))

(defn ^{:stratum 1} substitute-before-permit! [root retained substituted permit! child]
  (substitute! root retained)
  (reset! substituted true)
  (permit! child))

(defn ^{:stratum 1} idle-child! [held & _]
  (let [child (native/start! [descriptor/executable "-f" "-e" idle-program])]
    (reset! held child)
    child))

(defn ^{:stratum 1} reporting-child! [status _path expected _request]
  (native/start! [descriptor/executable "-f" "-e" reporting-program "--" (str (:storage/device-number expected))
                  (str (:storage/inode expected)) (str status)]))

(defn ^{:stratum 1} context! [parent]
  (let [root (durability/prepare-protected-directory! (fs/file parent root-name))
        retained (fs/path parent displaced-name)
        expected (identity/read-identity root)
        peer (runtime/require-peer!)]
    {:probe/root root
     :probe/retained retained
     :probe/expected expected
     :probe/peer peer}))

(defn ^{:stratum 1} relative-process! [root]
  (native/launch! root relative-entry []))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} release-child! [root child]
  (when child (descriptor/release! root (:probe/exit-timeout-ms budget) child)))

(comment budget)
