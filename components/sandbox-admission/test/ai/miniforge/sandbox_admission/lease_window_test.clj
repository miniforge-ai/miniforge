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
(ns ai.miniforge.sandbox-admission.lease-window-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-admission.fixtures :as fx]
   [ai.miniforge.sandbox-admission.interface.window :as window]
   [ai.miniforge.sandbox-admission.provision-test :as provision]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} exercise! [inspect!]
  (fx/with-store
    (fn [open]
      (with-redefs [signing/runtime-custody (constantly (signing/memory-custody))]
        (let [{:keys [ledger expected]} (open)
              now provision/epoch
              at (atom now)
              clock #(deref at)
              actor {:acting/principal-id fx/actor :acting/tenant-id fx/tenant :acting/established-at (str now)}
              record {:actor {:tenant fx/tenant} :environment-run (random-uuid) :environment-task (random-uuid)}
              request (:environment (provision/live record))
              root (grant/issue {:principal (str fx/actor) :effect-class :effect/provision
                                 :scope (provision/scope record) :constraints {:constraint/max-count 1}
                                 :expires-at (.plusSeconds now 60) :delegable? false} now)
              current (atom root)
              config {:provider (env/fake-provider) :clock clock :ledger ledger
                      :emit! identity :persist! (constantly nil)
                      :current-grant #(when (= % (:grant/id root)) @current)}
              controller (env/create-controller config)
              lease (:environment/lease (env/acquire! controller actor root request))
              target {:lease lease :environment (:environment-task record) :session (random-uuid) :installation (random-uuid)}
              prior {:decision (random-uuid) :action :withdraw-access :target target
                     :issued now :expires (.plusSeconds now 10)}
              stopped (atom [])
              ports {:controller controller :receipts (window/receipt-buffer) :receipt-limit 16
                     :acting actor :expected expected :clock clock
                     :preview! (fn [t] (swap! stopped conj t) :applied)}]
          (is (= lease (:environment/lease (env/active-lease controller actor lease))))
          (is (some? lease))
          (inspect! ports target prior {:stopped stopped :at at :current current :config config}))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} stop-despite-expiry-or-grant-loss
  (doseq [cause [:expiry :revocation]]
    (exercise!
     (fn [ports target prior {:keys [at current stopped config]}]
       (let [original @current
             {:keys [within-window? withdraw!]} (window/arm ports target prior)]
         (is (fn? within-window?))
         (when within-window?
           (is (true? (within-window? target)))
           (case cause
             :expiry (reset! at (.plusSeconds (:issued prior) 30))
             :revocation (reset! current nil))
           (is (not (within-window? target)))
           (let [report (withdraw! target cause)]
             (is (= {:execution :applied :preview :applied :prior prior :trigger cause :audit :pending} report)))
           (is (= [target] @stopped))
           (reset! at (:issued prior))
           (reset! current original)
           (is (not (within-window? target)))
           (is (nil? (window/arm (assoc ports :controller (env/create-controller config)) target prior)))))))))

(deftest ^{:stratum 1} refuse-altered-bindings
  (exercise!
   (fn [{:keys [controller acting] :as ports} target prior {:keys [stopped]}]
     (doseq [bad [nil (sorted-map "a" 1) (dissoc ports :preview!)
                  (assoc-in ports [:expected :other] true)
                  (assoc-in ports [:acting :acting/principal-id] (random-uuid))
                  (assoc-in ports [:acting :acting/tenant-id] (random-uuid))]]
       (is (nil? (window/arm bad target prior))))
     (is (nil? (window/arm ports target (assoc prior :expires (.plusSeconds (:issued prior) 31)))))
     (doseq [bad [(assoc target :environment (random-uuid))
                  (update-in target [:lease :lease/generation] inc)
                  (assoc-in target [:lease :lease/environment-uid] "other")]]
       (is (nil? (window/arm ports bad (assoc prior :target bad)))))
     (let [{:keys [within-window? withdraw!]} (window/arm ports target prior)
           other (assoc target :session (random-uuid))]
       (is (fn? withdraw!))
       (when withdraw!
         (is (not (within-window? other)))
         (is (= :unconfirmed (:execution (withdraw! other :release))))
         (is (not (within-window? target)))
         (is (empty? @stopped))
         (is (= (:lease target) (:environment/lease (env/active-lease controller acting (:lease target))))))))))

(deftest ^{:stratum 1} retain-uncertainty-and-block-reentry
  (exercise!
   (fn [ports target prior {:keys [current stopped]}]
     (let [grant @current
           {:keys [within-window? withdraw!]} (window/arm ports target prior)]
       (reset! current nil)
       (is (not (within-window? target)))
       (reset! current grant)
       (is (not (within-window? target)))
       (with-redefs [env/cancel! (fn [& _] {:call/outcome :outcome/uncertain})]
         (is (= {:execution :unknown :preview :applied :prior prior :trigger :authority-lost :audit :pending}
                (withdraw! target :authority-lost))))
       (is (= [target] @stopped))
       (is (= :applied (:execution (withdraw! target :authority-lost))))))))

(deftest ^{:stratum 1} sample-after-probing-the-controller
  (exercise!
   (fn [ports target prior {:keys [at]}]
     (let [{:keys [within-window? withdraw!]} (window/arm ports target prior)
           active env/active-lease]
       (with-redefs [env/active-lease (fn [& args]
                                        (let [result (apply active args)]
                                          (reset! at (:expires prior))
                                          result))]
         (is (not (within-window? target))))
       (reset! at (:issued prior))
       (is (not (within-window? target)))
       (is (= :applied (:execution (withdraw! target :expiry))))))))

(deftest ^{:stratum 1} avoid-blocked-publication
  (exercise!
   (fn [ports target prior {:keys [stopped]}]
     (let [attempts (atom 0)
           sink (promise)
           blocked! (fn [_] (swap! attempts inc) (deref sink 50 nil))
           config (assoc-in ports [:controller :controller/emit!] blocked!)
           {:keys [within-window? withdraw!]} (window/arm config target prior)]
       (is (true? (within-window? target)))
       (is (= :applied (:execution (withdraw! target :release))))
       (is (= [target] @stopped))
       (is (zero? @attempts))
       (let [buffer (:receipts ports)
             receipt (window/pending buffer)]
         (is (uuid? (:receipt/id receipt)))
         (is (not (window/acknowledge! buffer (assoc receipt :receipt/id (random-uuid)))))
         (is (= receipt (window/pending buffer)))
         (is (window/acknowledge! buffer receipt))
         (is (not (window/acknowledge! buffer receipt)))
         (is (window/acknowledge! buffer (window/pending buffer)))
         (is (= :environment/cancel (:receipt/operation (window/pending buffer))))
         (is (window/acknowledge! buffer (window/pending buffer)))
         (is (nil? (window/pending buffer))))))))

(deftest ^{:stratum 1} still-withdraw-when-publication-falls-behind
  (exercise!
   (fn [ports target prior {:keys [stopped]}]
     (let [buffer (:receipts ports)
           {:keys [within-window? withdraw!]} (window/arm (assoc ports :receipt-limit 2) target prior)]
       (is (not (within-window? target)))
       (is (= :applied (:execution (withdraw! target :expiry))))
       (is (= [target] @stopped))
       (dotimes [_ 2] (is (window/acknowledge! buffer (window/pending buffer))))
       (is (= :environment/cancel (:receipt/operation (window/pending buffer))))
       (is (not (within-window? target)))))))

(deftest ^{:stratum 1} confirm-before-removing-the-oldest
  (exercise!
   (fn [ports {:keys [lease] :as target} prior _]
     (let [buffer (:receipts ports)
           {:keys [within-window? withdraw!]} (window/arm (assoc ports :receipt-limit 2) target prior)
           original (window/pending buffer)
           fence (java.util.concurrent.locks.ReentrantLock.)
           custody (signing/memory-custody)
           publish! (fn [db] (window/publish! (merge {:fence fence :custody custody} db) buffer fx/actor lease))]
       (is (uuid? (:receipt/id original)))
       (fx/with-replacement
         (fn [db replaced]
           (.lock fence)
           (try (is (= :pending (publish! db))) (finally (.unlock fence)))
           (is (= :pending (window/publish! (assoc db :fence fence :custody custody) buffer (random-uuid) lease)))
           (is (= :pending (window/publish! (assoc db :fence fence :custody custody) buffer fx/actor (update lease :lease/generation inc))))
           (is (= :pending (publish! replaced)))
           (is (empty? (store/entries (:ledger db))))
           (is (= :pending (publish! (fx/unconfirmed db))))
           (is (= original (window/pending buffer)))
           (is (= 1 (count (store/entries (:ledger db)))))
           (is (= :pending (publish! (assoc db :custody (signing/memory-custody)))))
           (is (= original (window/pending buffer)))
           (is (= :published (publish! db)))
           (is (= :idle (publish! db)))
           (is (true? (within-window? target)))
           (is (= :published (publish! db)))
           (is (= :applied (:execution (withdraw! target :release))))
           (is (= :environment/cancel (:receipt/operation (window/pending buffer))))
           (is (= :published (publish! db)))
           (is (= :idle (publish! db)))
           (is (= 3 (count (store/entries (:ledger db)))))))))))

(deftest ^{:stratum 1} retain-on-contention-corruption-and-interruption
  (exercise!
   (fn [ports {:keys [lease] :as target} prior _]
     (let [buffer (:receipts ports)
           arm (window/arm ports target prior)
           original (window/pending buffer)
           concurrent! (fn [db key row]
                         (is (true? ((:within-window? arm) target)))
                         (store/confirm-entry! db key row))
           fail! (fn [& _] (throw (ex-info "publication" {} (InterruptedException.))))]
       (fx/with-store
         (fn [open]
           (let [db (assoc (open) :fence (java.util.concurrent.locks.ReentrantLock.) :custody (signing/memory-custody))
                 publish! #(window/publish! % buffer fx/actor lease)
                 interrupted (fx/instrument db store/write-entry! fail!)
                 changed (fx/instrument (assoc db :read! (fn [ledger key]
                                                           (assoc-in (store/read-entry ledger key)
                                                                     [:ledger/entry :receipt :receipt/outcome] :outcome/failed)))
                                        store/write-entry! store/confirm-entry!)]
             (let [outcome (publish! interrupted)
                   interrupted? (Thread/interrupted)]
               (is (= :pending outcome))
               (is interrupted?))
             (is (= :pending (publish! changed)))
             (is (= original (window/pending buffer)))
             (is (= :published (publish! (fx/instrument db store/write-entry! concurrent!))))
             (is (not= original (window/pending buffer)))
             (is (= :published (publish! db)))
             (is (= :idle (publish! db))))))))))

(deftest ^{:stratum 1} confirm-the-current-lease-once-per-call
  (exercise!
   (fn [ports target prior {:keys [current]}]
     (let [{:keys [confirm-active! withdraw!]} (window/arm ports target prior)
           confirmed {:environment/lease (:lease target) :environment/expires-at (:expires prior)}
           read! env/active-lease
           calls (atom 0)
           check! (or confirm-active! (constantly nil))]
       (is (fn? confirm-active!))
       (with-redefs [env/active-lease (fn [& args] (swap! calls inc) (apply read! args))]
         (is (nil? (check! (update-in target [:lease :lease/generation] inc))))
         (is (zero? @calls))
         (is (= confirmed (check! target)))
         (is (= 1 @calls))
         (is (= confirmed (check! target)))
         (is (= 2 @calls))
         (reset! current nil)
         (is (nil? (check! target)))
         (is (= 3 @calls))
         (is (= :applied (:execution (withdraw! target :revocation))))
         (is (nil? (check! target)))
         (is (= 3 @calls)))))))

(deftest ^{:stratum 1} no-confirmation-if-the-window-closes-during-the-read
  (exercise!
   (fn [ports target prior {:keys [at]}]
     (let [{:keys [confirm-active!]} (window/arm ports target prior)
           read! env/active-lease]
       (is (fn? confirm-active!))
       (with-redefs [env/active-lease (fn [& args]
                                        (let [result (apply read! args)]
                                          (reset! at (:expires prior))
                                          result))]
         (is (nil? ((or confirm-active! (constantly nil)) target))))
       (is (= @at (:expires prior)))))))

(comment (refuse-altered-bindings))
