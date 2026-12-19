;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.record-call-fault-fixtures
  "Real child lifetimes with deliberately faulty protocol exchange."
  (:require [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.record-fixtures :as record]
            [ai.miniforge.file-durability.record-reply :as reply]
            [ai.miniforge.file-durability.wire-text :as wire]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} frame (reply/snapshot :created record/original))

(def ^{:stratum 0} timeout-ms
  "Bound a deliberately non-exiting child without depending on JVM startup."
  3000)

(def ^{:stratum 0 :private true} worker
  "Emit the valid frame only after the parent admits the child and sends the request."
  "my ($dev, $inode, $ready, $reply, $fault) = @ARGV;
   $| = 1;
   print qq($dev $inode\n);
   my $permit;
   sysread(STDIN, $permit, 1) == 1 && $permit eq '1' or exit 64;
   select(undef, undef, undef, undef) if $fault eq 'never-ready';
   print qq($ready\n);
   if ($fault eq 'blocked-stdin') { select(undef, undef, undef, 15); exit 71; }
   defined(do { local $/; scalar <STDIN> }) or exit 64;
   print qq($reply\n);
   print qq(trailing\n) if $fault eq 'trailing';
   select(undef, undef, undef, undef) if $fault eq 'never-exits';
   exit($fault eq 'wrong-exit' ? 7 : 0);")

(defn ^{:stratum 0} observe-frame! [seen read! input limit]
  (vreset! seen (read! input limit)))

(defn ^{:stratum 0} observe-release! [seen release! path timeout child]
  (vreset! seen child)
  (release! path timeout child))

(defn ^{:stratum 0} observe-send! [entered send! child request]
  (deliver entered true)
  (send! child request))

(defn ^{:stratum 0} track-deadline [budgets after-ms duration]
  (let [until (after-ms duration)]
    (swap! budgets assoc until duration)
    until))

(defn ^{:stratum 0} observe-wait [budgets waited remaining-ms until]
  (deliver waited (get @budgets until))
  (remaining-ms until))

(defn ^{:stratum 0} refuse-stop! [held stop! child timeout]
  (if (identical? @held child) false (stop! child timeout)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} start! [held fault {:storage/keys [device-number inode]} _budget]
  (let [argv [descriptor/executable "-f" "-e" worker "--" (str device-number) (str inode)
              (wire/encode :record/ready) (wire/encode frame) (name fault)]
        builder (ProcessBuilder. ^java.util.List argv)]
    (.clear (.environment builder))
    (vreset! held (.start builder))))

(comment frame)
