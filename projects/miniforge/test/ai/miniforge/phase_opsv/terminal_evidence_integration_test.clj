;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.terminal-evidence-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.coerce.interface :as coerce]
            [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.event-stream.interface :as stream]
            [ai.miniforge.phase-opsv.artifact-test-support :as f]
            [ai.miniforge.phase-opsv.interface :as opsv]
            [ai.miniforge.phase-opsv.pr-audit :as audit]
            [ai.miniforge.phase-opsv.pr-outcome :as outcome]
            [ai.miniforge.phase-opsv.terminal-test-support :as terminal :refer [with-ready]]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is]]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} terminal-output [ctx]
  (get-in ctx [:phase :result :output :anomaly/data :opsv/phase-output]))

(defn- ^{:stratum 0} refuse-snapshot [encode kind record]
  (if (= kind (get-in record [:artifact/metadata :opsv/material-kind]))
    (anomaly/anomaly :unavailable "snapshot unavailable" {})
    (encode record)))

(defn- ^{:stratum 0} refuse-successful-audit [record refuse? ctx transaction]
  (if (and (= :succeeded (:effect/state transaction)) (refuse?))
    (anomaly/anomaly :unavailable "audit failed" {:effect/transaction transaction})
    (record ctx transaction)))

(defn- ^{:stratum 0} actuate-with-audit [ready record]
  (with-redefs [audit/record! record]
    (f/run-last-phase ready)))

(defn- ^{:stratum 0} refuse-disposition [publish event-stream event]
  (if (and (= :opsv.actuation/disposition (:event/type event))
           (= :succeeded (:opsv/effect-state event)))
    (anomaly/anomaly :unavailable "disposition unavailable" {})
    (publish event-stream event)))

(defn- ^{:stratum 0} checkpoint-round-trip [directory completed]
  (let [file (io/file directory "terminal-checkpoint.edn")
        checkpoint (coerce/stringify-instants
                    (select-keys completed [:execution/id :execution/input :execution/status]))]
    (spit file (pr-str checkpoint))
    (assoc (edn/read-string (slurp file)) :execution/opts
           (assoc (:execution/opts completed) :event-stream
                  (or (:event-stream completed) (get-in completed [:execution/opts :event-stream]))))))

(deftest ^{:stratum 0} recovery-rejects-nonterminal-contexts-test
  (doseq [ctx [nil {} {:execution/input 42} {:execution/opts 42}
               {:execution/opts :invalid} {:phase {:name :opsv/execute}}]]
    (is (= :invalid-input (:anomaly/type (opsv/recover-actuation-evidence! ctx))))))

(defn- ^{:stratum 0} assert-confirmed-outcome [ready directory calls]
  (let [completed (f/run-last-phase ready)
        output (get-in completed [:phase :result :output])
        id (get-in output [:opsv/phase-artifact-ids :effect-transactions])
        published (artifact/read-published directory id)]
    (is (= :success (get-in completed [:phase :result :status])))
    (is (true? (get-in output [:opsv/evidence-bundle :evidence/outcome :outcome/success])))
    (is (= :standard (get-in output [:opsv/evidence-bundle :evidence/outcome :outcome/tier])))
    (is (= (:opsv/effect-transactions output) (:artifact/content published)))
    (is (= 2 (count @calls)))))

(defn- ^{:stratum 0} assert-reconciled-outcome [ready _directory _calls]
  (let [completed (f/run-last-phase ready)
        output (get-in completed [:phase :result :output])
        transaction (assoc (first (:opsv/effect-transactions output)) :effect/state :reconciled :effect/matched? true)
        failure (anomaly/anomaly :unavailable "audit failed" {:effect/transaction transaction})
        retained (get-in (outcome/retain-failure output failure) [:anomaly/data :opsv/phase-output])]
    (is (= [transaction] (:opsv/effect-transactions retained)))
    (is (= (:opsv/actuation-record output) (:opsv/actuation-record retained)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} assert-recovery-snapshot-failure [ready _directory calls]
  (let [completed (terminal/run-with-publication-failure ready :evidence-bundle)]
    (doseq [kind [:checkpoint :terminal-checkpoint]]
      (let [encode (partial refuse-snapshot artifact/encode-snapshot kind)
            recovered (with-redefs [artifact/encode-snapshot encode]
                        (opsv/recover-actuation-evidence! completed))]
        (is (anomaly/anomaly? recovered))
        (is (= :unavailable (:anomaly/type recovered)))
        (is (= (:opsv/effect-transactions (terminal-output completed))
               (get-in recovered [:anomaly/data :opsv/phase-output :opsv/effect-transactions])))
        (is (= 2 (count @calls)))))))

(defn- ^{:stratum 1} assert-late-publication-recovery [kind ready directory calls]
  (let [completed (terminal/run-with-publication-failure ready kind)
        retained (terminal-output completed)
        recovered (opsv/recover-actuation-evidence! (checkpoint-round-trip directory completed))
        published (stream/get-events (:event-stream ready))
        again (opsv/recover-actuation-evidence! (checkpoint-round-trip directory completed))
        output (terminal-output recovered)]
    (is (= :error (get-in completed [:phase :result :status])))
    (is (map? (:opsv/phase-failure retained)))
    (is (= :error (get-in recovered [:phase :result :status])))
    (is (map? (:opsv/evidence-bundle output)))
    (is (= (:opsv/effect-transactions retained) (:opsv/effect-transactions output)))
    (is (= published (stream/get-events (:event-stream ready))))
    (is (= (:opsv/evidence-bundle output) (:opsv/evidence-bundle (terminal-output again))))
    (is (= ["https://github.com/example/opsv/pull/17"]
           (get-in output [:opsv/actuation-record :pr-refs])))
    (is (= 2 (count @calls)))))

(defn- ^{:stratum 1} assert-unknown-outcome [ready directory calls]
  (let [completed (f/run-last-phase
                   (assoc-in ready [:execution/opts :opsv/pr-execution :provider :run-command]
                             (partial terminal/unsuccessful-command calls)))
        output (terminal-output completed)
        bundle (:opsv/evidence-bundle output)
        records (mapv #(artifact/read-published directory %) (:opsv/artifact-refs output))]
    (is (= :error (get-in completed [:phase :result :status])))
    (is (false? (get-in bundle [:evidence/outcome :outcome/success])))
    (is (= :standard (get-in bundle [:evidence/outcome :outcome/tier])))
    (is (m/validate evidence/OpsvEvidence (:evidence/opsv bundle)))
    (is (= :unknown-outcome (get-in output [:opsv/effect-transactions 0 :effect/state])))
    (is (= 1 (count (get-in bundle [:evidence/opsv :opsv/grant-refs]))))
    (is (empty? (get-in bundle [:evidence/opsv :opsv/actuation :pr-refs])))
    (is (some #(= :effect-transactions (get-in % [:artifact/metadata :opsv/material-kind])) records))
    (is (= ["GET" "POST"] (mapv #(get-in % [:arguments 6]) @calls)))
    (is (= bundle (:opsv/evidence-bundle (opsv/publish-finalized-evidence! completed))))))

(defn- ^{:stratum 1} assert-retryable-audit-failure [ready _ calls]
  (let [fail-once? (atom true)
        refuse? (partial compare-and-set! fail-once? true false)
        record (partial refuse-successful-audit audit/record! refuse?)
        completed (actuate-with-audit ready record)
        output (terminal-output completed)
        bundle (:opsv/evidence-bundle output)]
    (is (= :error (get-in completed [:phase :result :status])))
    (is (= :succeeded (get-in output [:opsv/effect-transactions 0 :effect/state])))
    (is (= :pr-only (get-in bundle [:evidence/opsv :opsv/actuation :effective-actuation-mode])))
    (is (= ["https://github.com/example/opsv/pull/17"]
           (get-in bundle [:evidence/opsv :opsv/actuation :pr-refs])))
    (is (false? (get-in bundle [:evidence/outcome :outcome/success])))
    (is (= 2 (count @calls)))))

(defn- ^{:stratum 1} assert-persistent-audit-failure [ready _ calls]
  (let [record (partial refuse-successful-audit audit/record! (constantly true))
        completed (actuate-with-audit ready record)
        output (terminal-output completed)
        recovered (opsv/recover-actuation-evidence! (dissoc completed :opsv/evidence-assembly-store))
        again (opsv/recover-actuation-evidence! (dissoc recovered :opsv/evidence-assembly-store))]
    (is (= :error (get-in completed [:phase :result :status])))
    (is (= :succeeded (get-in output [:opsv/effect-transactions 0 :effect/state])))
    (is (nil? (:opsv/evidence-bundle output)))
    (f/assert-blocked-transform completed)
    (f/assert-blocked-transform (update completed :execution/opts dissoc :opsv/evidence-base))
    (is (anomaly/anomaly? (get-in completed [:phase :result :output :anomaly/data :opsv/evidence-failure])))
    (is (= :assembling
           (:opsv.assembly/status
            (evidence/get-opsv-assembly (:opsv/evidence-assembly-store completed)
                                        (get-in completed [:execution/input :opsv/evidence-bundle-id])))))
    (is (= :error (get-in recovered [:phase :result :status])))
    (is (false? (get-in (terminal-output recovered) [:opsv/evidence-bundle :evidence/outcome :outcome/success])))
    (is (= :finalized (get-in recovered [:execution/input :opsv/evidence-assembly :opsv.assembly/status])))
    (is (nil? (get-in recovered [:phase :result :output :anomaly/data :opsv/evidence-failure])))
    (terminal/assert-bundle-republication (terminal-output recovered) (terminal-output again))
    (is (= 2 (count @calls)))))

(defn- ^{:stratum 1} assert-checkpoint-recovery [ready directory calls]
  (let [record (partial refuse-successful-audit audit/record! (constantly true))
        completed (actuate-with-audit (assoc-in ready [:execution/workflow :workflow/tier] :critical) record)
        saved (checkpoint-round-trip directory completed)
        recovered (opsv/recover-actuation-evidence! saved)
        again (opsv/recover-actuation-evidence! (checkpoint-round-trip directory recovered))
        tampered (assoc-in saved [:execution/input :opsv/terminal-snapshot] "corrupt")]
    (is (nil? (:phase saved)))
    (is (nil? (:execution/workflow saved)))
    (is (map? (opsv/recover-actuation-evidence! (assoc saved :execution/opts nil))))
    (doseq [opts [42 :invalid [] "invalid"]]
      (is (= :invalid-input (:anomaly/type (opsv/recover-actuation-evidence!
                                            (assoc saved :execution/opts opts))))))
    (is (= :error (get-in recovered [:phase :result :status])))
    (is (= :failed (get-in recovered [:phase :status])))
    (doseq [key [:status :ended-at :duration-ms :metrics]]
      (is (= (get-in completed [:phase key]) (get-in recovered [:phase key]))))
    (is (= (get-in completed [:phase :result :metrics :duration-ms])
           (get-in recovered [:phase :result :metrics :duration-ms])))
    (is (= (:opsv/effect-transactions (terminal-output completed))
           (:opsv/effect-transactions (terminal-output recovered))))
    (is (false? (get-in (terminal-output recovered) [:opsv/evidence-bundle :evidence/outcome :outcome/success])))
    (is (= :critical (get-in (terminal-output recovered) [:opsv/evidence-bundle :evidence/outcome :outcome/tier])))
    (terminal/assert-bundle-republication (terminal-output recovered) (terminal-output again))
    (is (anomaly/anomaly? (opsv/recover-actuation-evidence! tampered)))
    (is (= 2 (count @calls)))))

(defn- ^{:stratum 1} assert-pending-disposition [ready directory calls]
  (let [publish (partial refuse-disposition stream/publish!)
        completed (with-redefs [stream/publish! publish] (f/run-last-phase ready))
        event-stream (:event-stream ready)
        before (stream/get-events event-stream)
        _ (stream/publish! event-stream (stream/phase-started event-stream (:execution/id ready) :opsv/actuate))
        recovered (opsv/recover-actuation-evidence! (checkpoint-round-trip directory completed))
        output (terminal-output recovered)
        records (stream/get-events event-stream)
        bundle (:opsv/evidence-bundle output)]
    (is (= :error (get-in completed [:phase :result :status])))
    (is (= 1 (count (:opsv/disposition-events (terminal-output completed)))))
    (is (= before (take (count before) records)))
    (is (= (range (count records)) (sort (map :event/sequence-number records))))
    (is (= (count records) (get-in @event-stream [:sequence-numbers (:execution/id ready)])))
    (is (= (count records) (get-in bundle [:evidence/event-links 0 :event-links/event-count])))
    (is (false? (get-in bundle [:evidence/outcome :outcome/success])))
    (is (= bundle (:opsv/evidence-bundle (terminal/recovery-output recovered))))
    (is (= records (stream/get-events event-stream)))
    (is (= 2 (count @calls)))))

(deftest ^{:stratum 1} confirmed-provider-success-publishes-real-transaction-evidence-test
  (with-ready assert-confirmed-outcome))

(deftest ^{:stratum 1} confirmed-reconciliation-survives-terminal-failure-test
  (with-ready assert-reconciled-outcome))

(defn- ^{:stratum 1} assert-opt-in-required [ready _directory calls]
  (let [legacy (update ready :execution/opts dissoc :opsv/evidence-base)
        invalid (assoc-in legacy [:execution/opts :opsv/pr-execution :clock] nil)
        completed (f/run-last-phase invalid)
        corrected (assoc completed :execution/opts (:execution/opts ready))]
    (is (= :error (get-in completed [:phase :result :status])))
    (is (map? (terminal-output completed)))
    (is (not (contains? (:execution/input completed) :opsv/terminal-snapshot)))
    (is (empty? @calls))
    (is (= :success (get-in (f/run-last-phase corrected) [:phase :result :status])))
    (is (= 2 (count @calls)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} post-actuation-publication-failures-recover-without-provider-replay-test
  (doseq [kind [:actuation :effect-transactions :evidence-bundle :event]]
    (with-ready (partial assert-late-publication-recovery kind))))

(deftest ^{:stratum 2} recovery-surfaces-unusable-snapshot-test
  (with-ready assert-recovery-snapshot-failure))

(deftest ^{:stratum 2} unknown-provider-outcome-finalizes-failure-with-real-transaction-test
  (with-ready assert-unknown-outcome))

(deftest ^{:stratum 2} failed-post-mutation-audit-retains-confirmed-provider-success-test
  (with-ready assert-retryable-audit-failure))

(deftest ^{:stratum 2} persistent-audit-failure-retains-outcome-without-finalizing-test
  (with-ready assert-persistent-audit-failure))

(deftest ^{:stratum 2} terminal-checkpoint-restores-exact-outcome-without-provider-replay-test
  (with-ready assert-checkpoint-recovery))

(deftest ^{:stratum 2} pending-disposition-retains-its-original-sequence-reservation
  (with-ready assert-pending-disposition))

(deftest ^{:stratum 2} legacy-caller-without-evidence-opt-in-can-correct-runtime-options
  (with-ready assert-opt-in-required))

(comment
  (clojure.test/run-tests 'ai.miniforge.phase-opsv.terminal-evidence-integration-test))
