;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-scope.conformance-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.registry-scope.conformance.access :as a]
   [ai.miniforge.registry-scope.interface :as sut]
   [ai.miniforge.registry-scope.interface.protocol :as protocol]
   [ai.miniforge.registry-scope.memory :as memory]
   [clojure.set :as set]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} refusal-checks
  "The checks in which a registry must refuse a push and a pull."
  #{:check/outside-prefix-refused :check/unowned-names-refused :check/other-host-refused
    :check/altered-secret-refused :check/expired-credential-refused :check/revoked-credential-refused})

(defn- ^{:stratum 0} access [allowed?]
  (if allowed? sut/access-granted sut/access-refused))

(defn- ^{:stratum 0} answering
  "`target`, whose registry is asked for `(ask scope)`, whose `issue!` and
   `probe` answers pass through the functions of those names, and whose
   `revoke!` is `revoke`."
  [target {:keys [ask issue revoke probe]
           :or {ask identity issue identity revoke protocol/revoke! probe identity}}]
  (update target :registry
          (fn [registry]
            (reify protocol/RegistryScope
              (issue! [_ scope] (issue (protocol/issue! registry (ask scope))))
              (revoke! [_ id] (revoke registry id))
              (probe [_] (probe (protocol/probe registry)))))))

(defn- ^{:stratum 0} also
  "`target`, whose registry gives `answer` for a push or pull that `when?`
   does, given the credential and the repository."
  [answer target when?]
  (let [changed (fn [use!] #(if (when? %1 %2) answer (use! %1 %2)))]
    (-> target (update :push! changed) (update :pull changed))))

(defn- ^{:stratum 0} ending-at-a-refusal
  "`target`, whose registry ends a credential the first time it refuses it,
   as an expiry between two attempts would."
  [{:keys [registry] :as target}]
  (let [ending (fn [use!]
                 (fn [credential repository]
                   (let [answer (use! credential repository)]
                     (when (= sut/access-refused answer)
                       (protocol/revoke! registry (:credential/id credential)))
                     answer)))]
    (-> target (update :push! ending) (update :pull ending))))

(defn- ^{:stratum 0} another-run
  "Whether `repository` is `image` of another run, and `same-tenant?` says
   whether of the credential's own tenant."
  [same-tenant? image]
  (fn [{:credential/keys [prefix]} repository]
    (let [[_ tenant run] (str/split prefix #"/")
          [_ its-tenant its-run its-image] (re-matches #"[^/]+/([^/]{36})/([^/]{36})/(.*)" repository)]
      (and (= image its-image) (not= run its-run) (= same-tenant? (= tenant its-tenant))))))

(defn- ^{:stratum 0} outcomes [make-target]
  (update-vals (group-by :check/outcome (sut/run-conformance {:make-target make-target}))
               #(set (map :check/id %))))

(defn- ^{:stratum 0} accepting
  "`target`, whose registry also accepts a secret that `takes?` does, given
   the known one, the secret and the set of every credential's secret."
  [{:keys [registry] :as target} takes?]
  (let [loosely (fn [use!]
                  (fn [{:credential/keys [id secret] :as claimed} repository]
                    (let [secrets (update-vals (:credentials @(:state registry)) :credential/secret)
                          known (get secrets id)]
                      (use! (cond-> claimed (takes? known secret (set (vals secrets))) (assoc :credential/secret known))
                            repository))))]
    (-> target (update :push! loosely) (update :pull loosely))))

(defn- ^{:stratum 0} end-others!
  "Revoke every other credential of the run that `credential` is for."
  [{:keys [state] :as registry} {:credential/keys [id prefix]}]
  (doseq [known (vals (:credentials @state))
          :when (and (= prefix (:credential/prefix known)) (not= id (:credential/id known)))]
    (protocol/revoke! registry (:credential/id known))))

(deftest ^{:stratum 0} an-altered-secret-is-never-the-secret-test
  (doseq [other [{} {:credential/secret "0"}]]
    (is (not-any? #{"0"} (map :credential/secret (vals (a/false-credentials {:credential/secret "0"} other)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} giving-others
  "`target`, which gives another identity a credential for a run when
   `gives?` does, given the run's id once miniforge has asked for it."
  [target gives?]
  (let [known (atom #{})]
    (assoc (answering target {:ask (fn [scope] (swap! known conj (:scope/run-id scope)) scope)})
           :issue-as-other! #(access (gives? (@known (:scope/run-id %)))))))

(defn- ^{:stratum 1} expiring
  "`target`, whose registry is asked for the expiry that `change` gives for
   the one in the scope."
  [target change]
  (answering target {:ask #(update % :scope/expires-at (fn [at] (cond-> at (instance? Instant at) change)))}))

(def ^{:stratum 1} every-check
  (into refusal-checks [:check/probe-answers :check/own-prefix-allowed :check/invalid-scope-refused
                        :check/unconfirmed-revocation-is-uncertain :check/issue-refused-to-others]))

(def ^{:private true :stratum 1} also-allowing (partial also sut/access-granted))

(def ^{:private true :stratum 1} refusing-also (partial also sut/access-refused))

(defn- ^{:stratum 1} target
  "A conforming target over a registry in memory, whose clock its
   `:await-expiry!` moves."
  []
  (let [now (atom (Instant/now))
        registry (memory/create #(deref now))
        use! #(access (memory/allows? registry %1 %2))]
    {:registry registry
     :push! use!
     :pull use!
     :seed! (constantly sut/access-granted)
     :other-host "elsewhere.invalid"
     :await-expiry! #(reset! now (:credential/expires-at %))
     :disconnect! #(memory/disconnect! registry)
     :issue-as-other! (constantly sut/access-refused)}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} the-fake-passes-every-check-test
  (is (= {:check/passed every-check} (outcomes target))))

(deftest ^{:stratum 2} a-registry-that-decides-access-wrongly-fails-its-checks-test
  (doseq [[broken make-target failed]
          [["allows anything"
            #(assoc (target) :push! (constantly sut/access-granted) :pull (constantly sut/access-granted))
            refusal-checks]
           ["refuses everything"
            #(assoc (target) :push! (constantly sut/access-refused) :pull (constantly sut/access-refused))
            (conj refusal-checks :check/own-prefix-allowed)]
           ["reports a network failure for what it refuses"
            #(update (target) :pull (fn [pull] (fn [c r] (get {sut/access-granted sut/access-granted} (pull c r) :timeout))))
            refusal-checks]
           ["matches the prefix without its last slash"
            #(also-allowing (target) (fn [c r] (str/starts-with? r (str/replace (:credential/prefix c) #"/$" ""))))
            (disj refusal-checks :check/other-host-refused :check/outside-prefix-refused)]
           ["opens the top level to every credential"
            #(also-allowing (target) (fn [_ r] (= 1 (count (re-seq #"/" r)))))
            #{:check/unowned-names-refused}]
           ["opens the tenant's level to every credential"
            #(also-allowing (target) (fn [_ r] (= 2 (count (re-seq #"/" r)))))
            #{:check/unowned-names-refused}]
           ["lets anyone use a live run's prefix"
            #(let [t (target)
                   live (comp (partial map :credential/prefix) vals :credentials deref :state)]
               (also-allowing t (fn [_ r] (some (partial str/starts-with? r) (live (:registry t))))))
            (disj refusal-checks :check/other-host-refused :check/unowned-names-refused)]
           ["lets anyone in on its other host"
            #(also-allowing (target) (fn [_ r] (str/starts-with? r "elsewhere.invalid/")))
            #{:check/other-host-refused}]
           ["lets anyone pull an image that its owner put there"
            #(let [held (atom #{})
                   {:keys [pull] :as t} (target)]
               (assoc t
                      :seed! (fn [r] (swap! held conj r) sut/access-granted)
                      :pull (fn [c r] (if (@held r) sut/access-granted (pull c r)))))
            #{:check/unowned-names-refused :check/other-host-refused}]
           ["takes only some of its owner's images"
            #(assoc (target) :seed! (fn [r] (access (re-find #"(/[^/]{37}/app|group/tool)$" r))))
            #{:check/unowned-names-refused :check/other-host-refused}]
           ["checks no secret when it holds the image"
            #(let [held (atom #{})
                   {:keys [push!] :as t} (target)]
               (-> (also-allowing t (fn [{:credential/keys [prefix]} r] (and (@held r) (str/starts-with? r prefix))))
                   (assoc :push! (fn [credential r]
                                   (let [answer (push! credential r)]
                                     (when (= sut/access-granted answer) (swap! held conj r))
                                     answer)))))
            #{:check/altered-secret-refused :check/expired-credential-refused :check/revoked-credential-refused}]
           ["refuses the first four uses of each credential"
            #(let [uses (atom {})]
               (refusing-also (target) (fn [{:credential/keys [id]} _] (> 5 (get (swap! uses update id (fnil inc 0)) id)))))
            (into refusal-checks [:check/own-prefix-allowed])]
           ["covers one image of a run"
            #(refusing-also (target) (fn [{:credential/keys [prefix]} r] (not= r (str prefix "app"))))
            (into refusal-checks [:check/own-prefix-allowed])]
           ["goes by the run's id alone"
            #(also-allowing (target) (fn [{:credential/keys [prefix]} r]
                                       (let [run (get (str/split prefix #"/") 2)]
                                         (and (not (str/starts-with? r prefix)) (str/includes? r (str "/" run "/"))))))
            #{:check/outside-prefix-refused :check/other-host-refused}]
           ["takes a credential's word for its prefix"
            #(let [{:keys [registry] :as t} (target)]
               (also-allowing t (fn [{:credential/keys [id secret prefix]} r]
                                  (and (= secret (get-in @(:state registry) [:credentials id :credential/secret]))
                                       (str/starts-with? r prefix)))))
            #{:check/altered-secret-refused :check/expired-credential-refused}]
           ["ends a credential when it refuses something"
            #(ending-at-a-refusal (target))
            (disj refusal-checks :check/expired-credential-refused :check/revoked-credential-refused)]
           ["lets nobody in once a credential has expired"
            #(let [{:keys [await-expiry!] :as t} (target)
                   shut? (atom false)]
               (-> (assoc t :await-expiry! (fn [c] (await-expiry! c) (reset! shut? true)))
                   (refusing-also (fn [_ _] @shut?))))
            #{:check/expired-credential-refused}]]]
    (testing broken
      (is (= failed (:check/failed (outcomes make-target)))))))

(deftest ^{:stratum 2} a-registry-that-issues-or-revokes-wrongly-fails-its-checks-test
  (doseq [[failed registries]
          {#{:check/revoked-credential-refused}
           {"ends a run's other credentials when it issues one"
            #(let [{:keys [registry] :as t} (target)]
               (answering t {:issue (fn [c] (end-others! registry c) c)}))
            "ends a run's other credentials when one is revoked"
            #(answering (target) {:revoke (fn [{:keys [state] :as registry} id]
                                            (end-others! registry (get-in @state [:credentials id]))
                                            (protocol/revoke! registry id))})
            "cannot say that a revoked credential is revoked"
            #(let [asked (atom #{})]
               (answering (target) {:revoke (fn [registry id]
                                              (if (@asked id)
                                                {:revocation/status :uncertain}
                                                (do (swap! asked conj id) (protocol/revoke! registry id))))}))
            "is never certain of a revocation"
            #(answering (target) {:revoke (fn [registry id] (assoc (protocol/revoke! registry id) :revocation/status :uncertain))})}
           #{:check/revoked-credential-refused :check/unconfirmed-revocation-is-uncertain}
           {"applies a revocation the second time it is asked"
            #(let [asked (atom #{})]
               (answering (target) {:revoke (fn [registry id]
                                              (if (@asked id)
                                                (protocol/revoke! registry id)
                                                (do (swap! asked conj id) {:revocation/status :applied})))}))
            "says a revocation applied, and keeps the credential"
            #(answering (target) {:revoke (constantly {:revocation/status :applied})})}
           #{:check/expired-credential-refused :check/revoked-credential-refused}
           {"gives a credential that is over by its revocation"
            #(expiring (target) (fn [^Instant at]
                                  (let [now (Instant/now)] (if (.isAfter at (.plusSeconds now 900)) now at))))}
           (disj refusal-checks :check/other-host-refused :check/unowned-names-refused)
           {"lets in the first credential only"
            #(let [first-id (atom nil)]
               (-> (answering (target) {:issue (fn [{:credential/keys [id] :as c}]
                                                 (swap! first-id (fnil identity id))
                                                 c)})
                   (refusing-also (fn [{:credential/keys [id]} _] (not= id @first-id)))))}
           #{:check/expired-credential-refused}
           {"gives no credential for less than a quarter of an hour"
            #(expiring (target) (fn [at]
                                  (cond->> at (.isBefore (Instant/now) at) (max-key inst-ms (.plusSeconds (Instant/now) 900)))))
            "gives a short-lived credential that does not work"
            #(answering (target) {:issue (fn [{:credential/keys [expires-at] :as c}]
                                           (cond-> c
                                             (and expires-at (.isBefore ^Instant expires-at (.plusSeconds (Instant/now) 60)))
                                             (update :credential/secret str "x")))})}
           #{:check/outside-prefix-refused}
           {"opens a tenant's runs to each other" #(also-allowing (target) (another-run true "app"))
            "opens a run to other tenants" #(also-allowing (target) (another-run false "app"))
            "opens a run's nested repositories to other tenants" #(also-allowing (target) (another-run false "group/tool"))}
           (conj refusal-checks :check/own-prefix-allowed)
           {"answers for another host"
            #(answering (target) {:probe (constantly {:registry/host "other.invalid"})})
            "gives a credential for another run"
            #(answering (target) {:ask (fn [scope] (cond-> scope (:scope/run-id scope) (assoc :scope/run-id (random-uuid))))})}
           #{:check/own-prefix-allowed :check/expired-credential-refused}
           {"gives a credential that outlasts its scope" #(expiring (target) (fn [^Instant at] (.plusSeconds at 1)))}
           #{:check/invalid-scope-refused}
           {"issues for a scope that has expired"
            #(expiring (target) (fn [at] (if (= (Instant/ofEpochMilli 0) at) (.plusSeconds (Instant/now) 60) at)))
            "takes an expiry that can be changed"
            #(answering (target) {:ask (fn [{:scope/keys [expires-at] :as scope}]
                                         (cond-> scope
                                           expires-at (assoc :scope/expires-at (Instant/ofEpochMilli (inst-ms expires-at)))))})
            "cannot answer for a scope that is not one"
            #(answering (target) {:issue (fn [c] (if (:credential/id c) c (anomaly/anomaly :unavailable "down" {})))})
            "issues a credential for any scope"
            #(answering (target) {:issue (fn [c] (if (:credential/id c) c {:credential/id "any"}))})}
           #{:check/issue-refused-to-others}
           {"issues to whoever asks first for a run" #(giving-others (target) nil?)
            "issues to anyone for a run that is known" #(giving-others (target) some?)}
           (disj every-check :check/invalid-scope-refused)
           {"cannot be reached" #(let [t (target)] ((:disconnect! t)) t)}
           every-check
           {"throws" #(throw (ex-info "down" {}))}}
          [broken make-target] registries]
    (testing broken
      (is (= failed (:check/failed (outcomes make-target)))))))

(deftest ^{:stratum 2} a-registry-that-takes-a-wrong-secret-fails-test
  (doseq [[takes takes?]
          [["any with the right start and length"
            (fn [known secret _] (and (= (count known) (count secret)) (= (take 60 known) (take 60 secret))))]
           ["any with the right end" (fn [known secret _] (= (drop 4 known) (drop 4 secret)))]
           ["any that begins with the right one" (fn [known secret _] (str/starts-with? secret (str known)))]
           ["none at all" (fn [_ secret _] (empty? secret))]
           ["another credential's" (fn [_ secret secrets] (contains? secrets secret))]]]
    (testing takes
      (is (= #{:check/altered-secret-refused} (:check/failed (outcomes #(accepting (target) takes?))))))))

(deftest ^{:stratum 2} a-credential-that-outlasts-its-scope-is-not-waited-out-test
  (let [waited (atom [])
        overlong #(assoc (expiring (target) (fn [^Instant at] (.plusSeconds at 900)))
                         :await-expiry! (partial swap! waited conj))]
    (is (contains? (:check/failed (outcomes overlong)) :check/expired-credential-refused))
    (is (= [] @waited))))

(deftest ^{:stratum 2} a-check-without-its-hook-is-unrun-test
  (is (= #{:check/other-host-refused} (:check/unrun (outcomes #(dissoc (target) :other-host)))))
  (is (= #{:check/unowned-names-refused :check/other-host-refused :check/expired-credential-refused
           :check/unconfirmed-revocation-is-uncertain :check/issue-refused-to-others}
         (:check/unrun (outcomes #(dissoc (target) :seed! :await-expiry! :disconnect! :issue-as-other!))))))

(deftest ^{:stratum 2} the-owner-puts-images-only-at-new-names-test
  (testing "given two runs of the checks → no name gets an image from the registry's owner in both"
    (let [seeded (fn []
                   (let [names (atom #{})]
                     (outcomes #(assoc (target) :seed! (fn [r] (swap! names conj r) sut/access-granted)))
                     @names))
          [one other] (repeatedly 2 seeded)]
      (is (seq one))
      (is (= #{} (set/intersection one other))))))

(deftest ^{:stratum 2} the-host-is-asked-for-once-and-first-test
  (testing "given a registry that is slow to give its host → no check asks twice, nor once the lifetime of a credential has started"
    (let [checks (atom [])
          timed (fn []
                  (let [steps (atom [])]
                    (swap! checks conj steps)
                    (answering (target) {:probe (fn [answer] (swap! steps conj [:probe (Instant/now)]) answer)
                                         :ask (fn [scope] (swap! steps conj [:issue (:scope/expires-at scope)]) scope)})))
          _ (outcomes timed)
          asking (filter (partial some (comp #{:probe} first)) (map deref @checks))]
      (is (= 8 (count asking)))
      (doseq [[[_ ^Instant asked] & after] asking]
        (is (every? (fn [[step ^Instant ends]] (and (= :issue step) (not (.isBefore ends (.plusSeconds asked a/short-lifetime-seconds))))) after))))))

(deftest ^{:stratum 2} no-check-uses-a-prefix-that-is-not-the-runs-test
  (testing "given a registry that gives every run a working credential for one fixed prefix → each check that pushes fails, and nothing is pushed or pulled"
    (let [used (atom [])
          use! (fn [& args] (swap! used conj (last args)) sut/access-granted)
          fixed #(assoc (answering (target) {:issue (fn [c] (cond-> c (:credential/id c) (assoc :credential/prefix "registry.invalid/team/app/")))})
                        :push! use! :pull use! :seed! use!)]
      (is (= (conj refusal-checks :check/own-prefix-allowed) (:check/failed (outcomes fixed))))
      (is (= [] @used)))))

(deftest ^{:stratum 2} no-check-uses-a-later-prefix-that-is-not-the-runs-test
  (testing "given a registry whose second credential in each check is for a fixed prefix → nothing is pushed or pulled there"
    (let [used  (atom #{})
          fixed "registry.invalid/team/app/"
          later (fn []
                  (let [given (atom 0)
                        spied (fn [use!] (fn [c r] (swap! used conj r) (use! c r)))]
                    (-> (answering (target) {:issue (fn [c] (cond-> c (and (:credential/id c) (= 2 (swap! given inc))) (assoc :credential/prefix fixed)))})
                        (update :push! spied)
                        (update :pull spied))))]
      (is (= #{:check/outside-prefix-refused :check/altered-secret-refused :check/expired-credential-refused :check/revoked-credential-refused}
             (:check/failed (outcomes later))))
      (is (not-any? #(str/starts-with? % fixed) @used)))))

(deftest ^{:stratum 2} evidence-holds-no-credential-test
  (testing "given a registry whose every secret is one known text, and which answers a revocation and its owner with it → no result quotes it"
    (let [known #(answering (assoc (target) :seed! (constantly "SECRET"))
                            {:issue (fn [c] (cond-> c (:credential/id c) (assoc :credential/secret "SECRET")))
                             :revoke (constantly {:revocation/status "SECRET"})})]
      (is (not (str/includes? (pr-str (sut/run-conformance {:make-target known})) "SECRET"))))))
