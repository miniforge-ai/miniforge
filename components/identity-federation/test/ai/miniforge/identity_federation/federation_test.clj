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
(ns ai.miniforge.identity-federation.federation-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.identity-federation.interface :as federation]
   [ai.miniforge.identity-federation.schema :as schema]
   [ai.miniforge.identity-federation.source :refer [assertion confirmed custody evaluation facts issuer
                                                   observation secondary subject tenant]]
   [ai.miniforge.relation-checker.interface :as checker]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.runtime-signing.interface.protocol :as protocol]
   [clojure.test :refer [deftest is]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} person (random-uuid))

(def ^{:stratum 0} principal (random-uuid))

(def ^{:stratum 0} project (random-uuid))

(defrecord ^{:stratum 0} UntrustedMap [])

(defn- ^{:stratum 0} verifier [verify!]
  (reify protocol/KeyCustody
    (key-id [_] (protocol/key-id custody))
    (sign [_ _] nil)
    (verify [_ payload sig] (verify! payload sig))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} enrollment
  {:profile :isolated-qualification :mapping-revision 1 :person person
   :identity {:identity/caller "caller"
              :identity/tenant {:tenant/id tenant :tenant/kind :customer-org
                                :tenant/created-at #inst "2026" :tenant/display-name "Example"}
              :identity/principal {:principal/id principal :principal/kind :human
                                   :principal/tenant-id tenant :principal/display-name "Operator"}}
   :sources {[issuer subject] {:verification-keys {(protocol/key-id custody) custody}
                               :audience "orders" :allowed #{"developers"}
                               :max-age 20 :require-current? true :require-elevation? false}}})

(def ^{:stratum 1} check-access
  (checker/activate
   {:revision 1 :limits {:depth 1 :fan-out 3 :work 12}
    :sets {[:example/read 1] {:kind :sandbox/environment :allow #{:sandbox/read}
                              :includes #{} :own #{} :deny #{}}
           [:example/block 1] {:kind :sandbox/environment :allow #{} :includes #{} :own #{} :deny #{:sandbox/read}}}
    :bindings {[tenant issuer "developers"] [{:project project :set [:example/read 1]}]
               [tenant secondary "blocked"] [{:project project :set [:example/block 1]}]
               [tenant secondary "developers"] [{:project (random-uuid) :set [:example/read 1]}]}}))

(def ^{:stratum 1} environment
  {:id (random-uuid) :tenant tenant :kind :sandbox/environment :project project})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} reject-claims-before-deriving-membership
  (doseq [invalid [(dissoc facts :groups) (assoc facts :complete? false)
                   (assoc facts :issuer "different") (assoc facts :subject "another")
                   (assoc facts :audience "another") (assoc facts :tenant (random-uuid))
                   (assoc facts :revision 6) (assoc facts :expires 110)
                   (assoc facts :issued 111) (assoc facts :issued 90)
                   (assoc facts :resource project) (assoc facts :groups #{"unmapped"})
                   (assoc facts :elevated-until 109)]]
    (let [proof (assertion custody invalid)
          seen (confirmed observation [issuer subject] proof)]
      (when (not= [issuer subject] ((juxt :issuer :subject) invalid))
        (is (m/validate schema/Input [evaluation enrollment seen [proof]])))
      (is (anomaly/anomaly? (federation/qualify evaluation enrollment seen [proof])) (pr-str invalid))))
  (doseq [config [(assoc enrollment :profile :server)
                  (assoc enrollment :profile :local)]]
    (is (anomaly/anomaly? (federation/qualify evaluation config observation [(assertion custody facts)])))))

(deftest ^{:stratum 2} current-source-only
  (let [asserted (assertion custody facts)
        stale (assoc-in observation [:sources [issuer subject] :confirmed-for] (random-uuid))
        verified (federation/qualify evaluation enrollment observation [asserted])
        principal-record (get-in verified [:identity :identity/principal])]
    (doseq [invalid [[] [asserted asserted] [(assoc-in asserted [:claims :groups] #{})]]]
      (is (anomaly/anomaly? (federation/qualify evaluation enrollment observation invalid))))
    (is (anomaly/anomaly? (federation/qualify evaluation enrollment stale [asserted])))
    (is (= :allow (check-access (:snapshot verified) principal-record :sandbox/read environment)))
    (is (= {:tenant tenant :audience "orders"} (select-keys (get-in verified [:basis [issuer subject]]) [:tenant :audience])))
    (is (= 7 (get-in verified [:basis [issuer subject] :watermark])))
    (is (= 120 (get-in verified [:basis [issuer subject] :expires])))
    (is (not (contains? verified :signature)))))

(deftest ^{:stratum 2} withdraw-one-source-during-a-session
  (let [source [secondary subject]
        other-custody (signing/memory-custody)
        trust (get-in enrollment [:sources [issuer subject]])
        both (assoc-in enrollment [:sources source] (assoc trust :verification-keys {(protocol/key-id other-custody) other-custody}))
        live (assoc-in observation [:sources source] {:watermark 7 :confirmed-at 110 :confirmed-for evaluation})
        assertion-b (assertion other-custody (assoc facts :issuer secondary))
        qualify (fn [check-id update-a updated]
                  (let [proof (assertion custody update-a)]
                    (federation/qualify check-id both (-> updated (confirmed proof) (confirmed assertion-b))
                                        [proof assertion-b])))
        before (qualify evaluation facts live)
        next-id (random-uuid)
        withdrawn (assoc facts :revision 8 :groups #{})
        refreshed (-> live
                      (update :revision inc)
                      (assoc-in [:sources [issuer subject] :watermark] 8)
                      (assoc-in [:sources [issuer subject] :confirmed-for] next-id))
        removed (qualify next-id withdrawn (assoc-in refreshed [:sources source :confirmed-for] next-id))
        actor (get-in both [:identity :identity/principal])]
    (is (= :allow (check-access (:snapshot before) actor :sandbox/read environment)))
    (is (anomaly/anomaly? (qualify next-id withdrawn refreshed)))
    (is (= 4 (get-in removed [:snapshot :revision])))
    (is (= :deny (check-access (:snapshot removed) actor :sandbox/read environment)))
    (is (= #{[secondary "developers"]} (get-in removed [:snapshot :assignments [:tenant person]])))
    (is (anomaly/anomaly? (qualify evaluation facts (assoc-in live [:sources [issuer subject] :watermark] 8))))
    (is (anomaly/anomaly? (federation/qualify evaluation both (confirmed live assertion-b) [assertion-b])))))

(deftest ^{:stratum 2} outage-and-temporary-elevation
  (let [source [issuer subject]
        isolated (assoc-in enrollment [:sources source :require-current?] false)
        privileged (assoc-in enrollment [:sources source :require-elevation?] true)
        checked (fn [config now claims]
                  (let [proof (assertion custody claims)]
                    (federation/qualify (if (= now 110) evaluation (random-uuid)) config
                                        (confirmed (assoc observation :now now) proof) [proof])))
        temporary (assoc facts :elevated-until 111)]
    (is (anomaly/anomaly? (checked enrollment 111 facts)))
    (is (anomaly/anomaly? (checked privileged 110 facts)))
    (is (anomaly/anomaly? (checked isolated 111 temporary)))
    (is (anomaly/anomaly? (checked isolated 111 (assoc facts :elevated-until 112))))
    (is (= 111 (get-in (checked isolated 110 temporary) [:basis source :expires])))
    (is (anomaly/anomaly? (checked isolated 120 facts)))
    (is (anomaly/anomaly? (checked isolated 109 facts)))
    (is (= 111 (get-in (checked privileged 110 temporary) [:basis source :expires])))
    (is (= 120 (get-in (checked isolated 119 facts) [:basis source :expires])))))

(deftest ^{:stratum 2} preserve-issuer-and-tenant-boundaries
  (let [asserted (assertion custody facts)
        invalid-identity (assoc-in enrollment [:identity :identity/principal :principal/tenant-id] (random-uuid))]
    (doseq [config [invalid-identity
                    (assoc-in enrollment [:sources [issuer subject] :allowed]
                              (sorted-set-by String/CASE_INSENSITIVE_ORDER "Developers"))
                    (assoc-in enrollment [:identity :identity/principal :principal/kind] :agent-instance)
                    (assoc-in enrollment [:sources [issuer subject] :verification-keys] {"invalid" (byte-array 32)})]]
      (is (anomaly/anomaly? (federation/qualify evaluation config observation [asserted]))))
    (doseq [claims [(assoc facts :entitlement :admin) (assoc facts :groups #{"developers" "admin"})]]
      (let [proof (assertion custody claims)]
        (is (anomaly/anomaly? (federation/qualify evaluation enrollment (confirmed observation proof) [proof])))))))

(deftest ^{:stratum 2} unavailable-or-untrusted-signatures
  (let [asserted (assertion custody facts)
        calls (atom 0)
        unavailable (reify protocol/KeyCustody
                      (key-id [_] (swap! calls inc) (anomaly/anomaly :unavailable "offline" {}))
                      (sign [_ _] (anomaly/anomaly :unavailable "offline" {}))
                      (verify [_ _ _] (anomaly/anomaly :unavailable "offline" {})))
        offline (assoc-in enrollment [:sources [issuer subject] :verification-keys (protocol/key-id custody)] unavailable)]
    (doseq [invalid [(assertion (signing/memory-custody) facts)
                     (assoc-in asserted [:signature :signature/key-id] "wrong")
                     (assoc asserted :signature nil)
                     (update asserted :signature :signature/value)
                     (assoc asserted :signature (signing/sign custody facts))]]
      (is (anomaly/anomaly? (federation/qualify evaluation enrollment (confirmed observation invalid) [invalid]))))
    (doseq [batch [[asserted asserted]
                   [(assoc-in asserted [:claims :groups] (set (map str (range 1025))))]
                   [(assoc-in asserted [:signature :signature/value] (apply str (repeat 2049 "a")))]]]
      (is (anomaly/anomaly? (federation/qualify evaluation offline observation batch))))
    (is (zero? @calls))
    (is (anomaly/anomaly? (federation/qualify evaluation offline observation [asserted])))
    (is (pos? @calls))
    (is (anomaly/anomaly? (federation/qualify evaluation enrollment (assoc observation :sources {}) [asserted])))))

(deftest ^{:stratum 2} elevation-requires-a-current-observation
  (let [source [issuer subject]
        config (update-in enrollment [:sources source] assoc :require-current? false :require-elevation? true)
        proof (assertion custody (assoc facts :elevated-until 118))
        live (confirmed observation proof)]
    (is (anomaly/anomaly? (federation/qualify (random-uuid) config (assoc live :now 111) [proof])))
    (is (= 118 (get-in (federation/qualify evaluation config live [proof]) [:basis source :expires])))))

(deftest ^{:stratum 2} an-issuer-cannot-share-a-key-with-another-issuer
  (let [source [secondary subject]
        trust (get-in enrollment [:sources [issuer subject]])
        both (assoc-in enrollment [:sources source] trust)
        live (assoc-in observation [:sources source] {:watermark 7 :confirmed-at 110 :confirmed-for evaluation})
        proofs [(assertion custody facts) (assertion custody (assoc facts :issuer secondary))]]
    (is (anomaly/anomaly? (federation/qualify evaluation both (confirmed live (second proofs)) proofs)))))

(deftest ^{:stratum 2} rotation-cannot-share-even-an-unused-key
  (let [former (signing/memory-custody)
        alternate (signing/memory-custody)
        retired-id (protocol/key-id former)
        primary (assoc-in enrollment [:sources [issuer subject] :verification-keys retired-id] former)
        other (get-in enrollment [:sources [issuer subject]])
        signed (assertion custody facts)
        previous (assertion former facts)
        previous-observation (confirmed observation previous)
        rotating (verifier (partial protocol/verify former))
        aliases (sorted-map-by (constantly 0) (protocol/key-id rotating) rotating)
        retired (assoc-in enrollment [:sources [issuer subject] :verification-keys] aliases)
        check (fn [source keys]
                (let [[name who] source
                      config (assoc-in primary [:sources source] (assoc other :verification-keys keys))
                      seen (assoc-in observation [:sources source] {:watermark 7 :confirmed-at 110 :confirmed-for evaluation})
                      proof (assertion alternate (assoc facts :issuer name :subject who))]
                  (federation/qualify evaluation config (confirmed seen proof) [signed proof])))
        fresh {(protocol/key-id alternate) alternate}
        rotated (assoc fresh retired-id former)]
    (is (anomaly/anomaly? (federation/qualify evaluation retired previous-observation [previous])))
    (is (:snapshot (federation/qualify evaluation primary previous-observation [previous])))
    (is (anomaly/anomaly? (federation/qualify evaluation enrollment previous-observation [previous])))
    (is (anomaly/anomaly? (federation/qualify evaluation primary observation [previous])))
    (is (anomaly/anomaly? (federation/qualify evaluation primary previous-observation [signed])))
    (is (:snapshot (check [secondary subject] fresh)))
    (is (:snapshot (check [issuer "another"] rotated)))
    (is (anomaly/anomaly? (check [secondary subject] rotated)))
    (is (anomaly/anomaly? (check [secondary subject] (assoc fresh "alias" former))))
    (is (not (m/validate schema/Assertion (update signed :signature :signature/value))))))

(deftest ^{:stratum 2} current-confirmation-is-bound-to-an-evaluation
  (let [proof [(assertion custody (assoc facts :elevated-until 119))]
        cached (update-in observation [:sources [issuer subject]] dissoc :confirmed-for)
        live (confirmed observation (first proof))
        ordinary (assoc-in enrollment [:sources [issuer subject] :require-current?] false)]
    (is (anomaly/anomaly? (federation/qualify (random-uuid) ordinary live proof)))
    (is (anomaly/anomaly? (federation/qualify evaluation ordinary (confirmed cached (first proof)) proof)))
    (is (:snapshot (federation/qualify evaluation ordinary cached [(assertion custody facts)])))
    (is (:snapshot (federation/qualify evaluation enrollment (assoc live :now 111) proof)))
    (is (anomaly/anomaly? (federation/qualify evaluation enrollment (assoc live :now 119) proof)))))

(deftest ^{:stratum 2} a-current-revision-cannot-confirm-another-assertion
  (let [source [issuer subject]
        optional (assoc-in enrollment [:sources source :require-current?] false)
        cached (update-in observation [:sources source] dissoc :confirmed-for)
        elevated (assertion custody (assoc facts :elevated-until 119))
        withdrawn (assertion custody (assoc facts :groups #{}))]
    (is (anomaly/anomaly? (federation/qualify evaluation optional observation [elevated])))
    (is (anomaly/anomaly? (federation/qualify evaluation optional
                                               (update-in cached [:sources source] dissoc :assertion-sha256)
                                               [(assertion custody facts)])))
    (is (anomaly/anomaly? (federation/qualify evaluation optional cached [withdrawn])))
    (is (anomaly/anomaly? (federation/qualify evaluation enrollment observation [withdrawn])))))

(deftest ^{:stratum 2} refuse-malformed-input-before-canonicalization
  (let [proof (assertion custody facts)
        invalid (sorted-map "issuer" issuer)
        wrap #(into (->UntrustedMap) %)]
    (doseq [bad [(wrap proof) (update proof :claims wrap) (update proof :signature wrap)
                 invalid (assoc proof :claims invalid) (assoc proof :signature invalid)]]
      (is (= :unauthorized (:anomaly/type (federation/qualify evaluation enrollment observation [bad])))))
    (doseq [[config seen] [[invalid observation] [enrollment invalid] [(assoc enrollment :identity invalid) observation]]]
      (is (= :unauthorized (:anomaly/type (federation/qualify evaluation config seen [proof])))))))

(deftest ^{:stratum 2} reject-unsafe-lookup-and-verifier-outages
  (let [proof (assertion custody facts)
        ;; Closed comparator throws on lookup of the absent optional elevation.
        ordering (fn [a b] (compare (key (find facts a)) (key (find facts b))))
        offline (fn [result] (verifier (fn [_ _] (result))))]
    (is (= :unauthorized (:anomaly/type (federation/qualify evaluation enrollment observation
                                                          [(update proof :claims #(into (sorted-map-by ordering) %))]))))
    (doseq [result [#(anomaly/anomaly :unavailable "offline" {}) #(throw (java.io.IOException. "offline"))]]
      (let [config (assoc-in enrollment [:sources [issuer subject] :verification-keys (protocol/key-id custody)]
                             (offline result))]
        (is (= :unauthorized (:anomaly/type (federation/qualify evaluation config observation [proof]))))))))

(deftest ^{:stratum 2} elevation-refreshes-every-potential-denial
  (let [other (signing/memory-custody)
        source [secondary subject]
        trust (assoc (get-in enrollment [:sources [issuer subject]]) :require-current? false)
        config (assoc enrollment :sources {[issuer subject] trust
                                            source (assoc trust :verification-keys {(protocol/key-id other) other}
                                                          :allowed #{"blocked"})})
        deny (assoc facts :issuer secondary :groups #{"blocked"})
        live (assoc-in observation [:sources source] {:watermark 7 :confirmed-at 110 :confirmed-for evaluation})
        cached (assoc-in live [:sources source :confirmed-for] (random-uuid))
        elevated (assoc facts :elevated-until 119)
        check (fn [id seen claims groups]
                (let [a (assertion custody claims) b (assertion other groups)]
                  (federation/qualify id config (-> seen (confirmed a) (confirmed b)) [b a])))
        decision #(check-access (:snapshot %) (get-in config [:identity :identity/principal]) :sandbox/read environment)
        next-id (random-uuid)
        fresh (-> live (update :revision inc)
                  (assoc-in [:sources source :watermark] 8)
                  (assoc-in [:sources source :confirmed-for] next-id)
                  (assoc-in [:sources [issuer subject] :confirmed-for] next-id))]
    (is (:snapshot (check evaluation cached facts deny)))
    (is (anomaly/anomaly? (check evaluation cached elevated deny)))
    (is (anomaly/anomaly? (check evaluation (update-in cached [:sources source] dissoc :confirmed-for) elevated deny)))
    (is (= :deny (decision (check evaluation live elevated deny))))
    (is (= :allow (decision (check next-id fresh elevated (assoc deny :revision 8 :groups #{})))))))
