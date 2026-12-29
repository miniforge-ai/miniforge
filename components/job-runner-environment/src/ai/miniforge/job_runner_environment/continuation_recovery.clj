;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.job-runner-environment.continuation-recovery
  "Follow durable successor placements under the original hosted job run lock."
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.job-runner-environment.checkpoint-launch :as launch]
            [ai.miniforge.job-runner-environment.placement :as placement]
            [ai.miniforge.job-runner-environment.session :as session]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} failed-source? [handoff]
  (and (:placement/id handoff) (= :settled (:placement/state handoff)) (= :failed (:placement/outcome handoff))))

(defn- ^{:stratum 0} expired? [environment successor]
  (let [expiry (get-in successor [:placement/request :environment/expires-at])]
    (and (inst? expiry) (<= (inst-ms expiry) (inst-ms ((env/model-clock environment)))))))

(defn- ^{:stratum 0} launch! [{:keys [authority model-profile continuation-plan! continuation-ports!] :as runtime}
                              cleanup! load! run-id inputs resources source accepted successor]
  (let [workflow (load!)
        planned (when (and workflow (not (anomaly/anomaly? workflow)))
                  (continuation-plan! workflow run-id inputs resources source accepted
                                      (cond
                                        (:placement/id successor) successor
                                        (:placement/absent? successor) nil
                                        :else {:placement/lookup-required? true})))]
    (cond
      (and (nil? planned) workflow (not (anomaly/anomaly? workflow)) (:placement/absent? successor)) :failed
      (not (placement/matches? planned model-profile run-id resources)) :pending
      :else
      (let [{:keys [ports restore!]} (continuation-ports! accepted planned)
            started (when (and (map? ports) (fn? restore!)) (launch/start! runtime planned (:placement/id source) ports restore!))]
        (if (:session started)
          (let [placed ((:successor-placement! authority) (:placement/id source))
                id (:placement/id placed)]
            (if id
              (placement/finish-outcome! authority id (session/execute! runtime planned started workflow run-id inputs)
                                         #(cleanup! placed))
              :pending))
          :pending)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} retained-outcome [{:keys [environment authority]} cleanup! successor]
  (let [{:placement/keys [id state closing? unresolved]} successor
        outcome (if (contains? unresolved :outcome)
                  ((:reconcile-placement-outcome! authority) id)
                  (:placement/outcome successor))]
    (cond
      (and (contains? unresolved :outcome) (not (#{:completed :failed :cancelled} outcome))) :pending
      (= :settled state) (or outcome :pending)
      outcome (if (true? (cleanup! successor)) outcome :pending)
      (or closing? (expired? environment successor))
      (placement/finish-outcome! authority id :failed #(cleanup! successor)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} follow!
  "Resolve the original failed worker's accepted checkpoint and its precise
   successor link. Existing terminal successor outcomes are recovered before
   asking for a new plan. With no link, a trusted nil plan declines continuation;
   pending publication or unavailable evidence keeps the job pending."
  [{:keys [authority] :as runtime} cleanup! load! run-id inputs resources initial]
  (loop [source initial]
    (let [id (:placement/id source)
          accepted ((:continuation-source! authority) id)
          successor ((:successor-placement! authority) id)
          outcome (when (and accepted (not (anomaly/anomaly? accepted)) (:placement/id successor))
                    (retained-outcome runtime cleanup! successor))]
      (cond
        (anomaly/anomaly? accepted) :pending
        (and (nil? accepted) (:placement/absent? successor)) :failed
        (nil? accepted) :pending
        (#{:completed :cancelled :pending} outcome) outcome
        (= :failed outcome)
        (let [current ((:successor-placement! authority) id)]
          (if (and (failed-source? current) (= (:placement/id successor) (:placement/id current)))
            (recur current) :pending))
        :else
        (let [result (launch! runtime cleanup! load! run-id inputs resources source accepted successor)]
          (if (= :failed result)
            (let [next ((:successor-placement! authority) id)]
              (cond
                (failed-source? next) (recur next)
                (:placement/absent? next) :failed
                :else :pending))
            result))))))
