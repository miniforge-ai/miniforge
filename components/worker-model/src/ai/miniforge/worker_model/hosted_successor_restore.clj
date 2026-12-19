;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.hosted-successor-restore
  "Acknowledge restoration before any successor launch can be reserved."
  (:require [ai.miniforge.agent-worker.interface :as worker]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.ledger-store.interface.protocol :as ledger]
            [ai.miniforge.worker-model.hosted-placement :as placement]
            [ai.miniforge.worker-model.hosted-placement-index :as index]
            [ai.miniforge.worker-model.hosted-successor-record :as successor]
            [ai.miniforge.worker-model.hosted-workload :as workload]
            [ai.miniforge.worker-model.workload-credential :as credential]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} exact? [id handoff link binding preparation]
  (let [intent (:successor/intent link)
        retained (:successor/accepted link)
        submission (:continuation/submission preparation)]
    (and (m/validate worker/Binding binding) (m/validate worker/Submission submission)
         (map? (:checkpoint/acceptance retained))
         (= id (:placement/id handoff) (get-in intent [:placement/request :environment/placement-id]))
         (= (:placement/predecessor-id handoff) (:successor/source-id link))
         (= binding (:placement/binding handoff) (:submission/binding submission))
         (= (:checkpoint/candidate retained) (:continuation/checkpoint preparation))
         (= (:checkpoint/acceptance retained) (:continuation/acceptance preparation))
         (= (get-in retained [:checkpoint/acceptance :proof/candidate-hash]) (:continuation/checkpoint-digest preparation))
         (= (:placement/config-digest intent) (hash/content-hash (:submission/config submission)))
         (= (:placement/prompt-digest intent) (hash/content-hash (:submission/prompt submission)))
         (set? (:continuation/effect-ids preparation))
         (every? uuid? (:continuation/effect-ids preparation))
         (nil? (:placement/closing? handoff)) (empty? (disj (:placement/unresolved handoff) :restored)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} restore! [placement-ledger root-ledger id binding preparation restore-material!]
  (anomaly/let-ok [row (ledger/read-entry placement-ledger [placement/prefix id :intent])
                   handoff (index/read-placement placement-ledger (:ledger/entry row))
                   linked (ledger/read-entry placement-ledger (successor/key-for (:placement/predecessor-id handoff)))]
    (if (and (= 1 (:ledger/revision row) (:ledger/revision linked))
             (exact? id handoff (:ledger/entry linked) binding preparation))
      (let [key [placement/prefix id :restored]
            marker {:placement/restore-digest (hash/content-hash preparation)
                    :placement/restore-binding binding
                    :placement/restore-checkpoint-digest (:continuation/checkpoint-digest preparation)}
            current (ledger/read-entry placement-ledger key)]
        (cond
          (and (= 1 (:ledger/revision current)) (= marker (:ledger/entry current))) true
          (:ledger/revision current) (credential/denied)
          :else (anomaly/let-ok [launched (workload/launch-recorded? {:authority-ledger root-ledger} binding)
                                 _ (if (false? launched) true (credential/denied))
                                 restored (restore-material! preparation)]
                  (if (true? restored) (index/ensure-entry! placement-ledger key marker) (credential/denied)))))
      (credential/denied))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} ensure! [{:keys [authority-ledger] :as options} root-ledger id binding preparation restore-material!]
  (placement/with-placement! options id
    #(restore! authority-ledger root-ledger id binding preparation restore-material!)))
