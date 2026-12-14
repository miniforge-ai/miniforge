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
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} refusal-checks
  "The checks in which a registry must refuse a push and a pull."
  #{:check/outside-prefix-refused :check/other-host-refused :check/altered-secret-refused
    :check/expired-credential-refused :check/revoked-credential-refused})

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

(defn- ^{:stratum 0} end-run!
  "Revoke every credential of the run that `id` is for."
  [{:keys [state] :as registry} id]
  (let [prefix (get-in @state [:credentials id :credential/prefix])]
    (run! (partial protocol/revoke! registry)
          (keys (filter (comp #{prefix} :credential/prefix val) (:credentials @state))))
    (protocol/revoke! registry id)))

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
            (disj refusal-checks :check/other-host-refused)]
           ["opens the top level to every credential"
            #(also-allowing (target) (fn [_ r] (= 1 (count (re-seq #"/" r)))))
            #{:check/outside-prefix-refused}]
           ["opens the tenant's level to every credential"
            #(also-allowing (target) (fn [_ r] (= 2 (count (re-seq #"/" r)))))
            #{:check/outside-prefix-refused}]
           ["lets anyone use a live run's prefix"
            #(let [t (target)
                   live (comp (partial map :credential/prefix) vals :credentials deref :state)]
               (also-allowing t (fn [_ r] (some (partial str/starts-with? r) (live (:registry t))))))
            (disj refusal-checks :check/other-host-refused)]
           ["goes by the name without the host"
            #(also-allowing (target) (fn [{:credential/keys [prefix]} r]
                                       (let [path (fn [text] (subs text (str/index-of text "/")))]
                                         (and (not (str/starts-with? r (first (str/split prefix #"/"))))
                                              (str/starts-with? (path r) (path prefix))))))
            #{:check/other-host-refused}]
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
            #{:check/outside-prefix-refused :check/other-host-refused :check/altered-secret-refused}]
           ["lets nobody in once a credential has expired"
            #(let [{:keys [await-expiry!] :as t} (target)
                   shut? (atom false)]
               (-> (assoc t :await-expiry! (fn [c] (await-expiry! c) (reset! shut? true)))
                   (refusing-also (fn [_ _] @shut?))))
            #{:check/expired-credential-refused}]]]
    (testing broken
      (is (= failed (:check/failed (outcomes make-target)))))))

(deftest ^{:stratum 2} a-registry-that-issues-or-revokes-wrongly-fails-its-checks-test
  (doseq [[broken make-target failed]
          [["applies a revocation the second time it is asked"
            #(let [asked (atom #{})]
               (answering (target) {:revoke (fn [registry id]
                                              (if (@asked id)
                                                (protocol/revoke! registry id)
                                                (do (swap! asked conj id) {:revocation/status :applied})))}))
            #{:check/revoked-credential-refused :check/unconfirmed-revocation-is-uncertain}]
           ["gives a credential that is over by its revocation"
            #(expiring (target) (fn [^Instant at]
                                  (let [now (Instant/now)] (if (.isAfter at (.plusSeconds now 900)) now at))))
            #{:check/expired-credential-refused :check/revoked-credential-refused}]
           ["lets in the first credential only"
            #(let [first-id (atom nil)]
               (-> (answering (target) {:issue (fn [{:credential/keys [id] :as c}]
                                                 (swap! first-id (fnil identity id))
                                                 c)})
                   (refusing-also (fn [{:credential/keys [id]} _] (not= id @first-id)))))
            (disj refusal-checks :check/other-host-refused)]
           ["gives no credential for less than a quarter of an hour"
            #(expiring (target) (fn [^Instant at]
                                  (let [now (Instant/now)
                                        least (.plusSeconds now 900)]
                                    (if (and (.isBefore now at) (.isBefore at least)) least at))))
            #{:check/expired-credential-refused}]
           ["gives a short-lived credential that does not work"
            #(answering (target) {:issue (fn [{:credential/keys [expires-at] :as c}]
                                           (cond-> c
                                             (and expires-at (.isBefore ^Instant expires-at (.plusSeconds (Instant/now) 60)))
                                             (update :credential/secret str "x")))})
            #{:check/expired-credential-refused}]
           ["ends a run's credential when it issues another"
            #(let [{:keys [registry] :as t} (target)]
               (answering t {:issue (fn [{:credential/keys [id prefix] :as c}]
                                      (doseq [known (vals (:credentials @(:state registry)))
                                              :when (and (= prefix (:credential/prefix known)) (not= id (:credential/id known)))]
                                        (protocol/revoke! registry (:credential/id known)))
                                      c)}))
            #{:check/revoked-credential-refused}]
           ["cannot say that a revoked credential is revoked"
            #(let [asked (atom #{})]
               (answering (target) {:revoke (fn [registry id]
                                              (if (@asked id)
                                                {:revocation/status :uncertain}
                                                (do (swap! asked conj id) (protocol/revoke! registry id))))}))
            #{:check/revoked-credential-refused}]
           ["opens a tenant's runs to each other"
            #(also-allowing (target) (another-run true "app"))
            #{:check/outside-prefix-refused}]
           ["opens a run to other tenants"
            #(also-allowing (target) (another-run false "app"))
            #{:check/outside-prefix-refused}]
           ["opens a run's nested repositories to other tenants"
            #(also-allowing (target) (another-run false "group/tool"))
            #{:check/outside-prefix-refused}]
           ["lets any credential pull any run's images"
            #(assoc (target) :pull (constantly sut/access-granted))
            refusal-checks]
           ["says a revocation applied, and keeps the credential"
            #(answering (target) {:revoke (constantly {:revocation/status :applied})})
            #{:check/revoked-credential-refused :check/unconfirmed-revocation-is-uncertain}]
           ["is never certain of a revocation"
            #(answering (target) {:revoke (fn [registry id] (assoc (protocol/revoke! registry id) :revocation/status :uncertain))})
            #{:check/revoked-credential-refused}]
           ["ends a run's every credential when one is revoked"
            #(answering (target) {:revoke end-run!})
            #{:check/revoked-credential-refused}]
           ["answers for another host"
            #(answering (target) {:probe (constantly {:registry/host "other.invalid"})})
            #{:check/own-prefix-allowed}]
           ["gives a credential that outlasts its scope"
            #(expiring (target) (fn [^Instant at] (.plusSeconds at 1)))
            #{:check/own-prefix-allowed :check/expired-credential-refused}]
           ["gives a credential for another run"
            #(answering (target) {:ask (fn [scope] (cond-> scope (:scope/run-id scope) (assoc :scope/run-id (random-uuid))))})
            #{:check/own-prefix-allowed}]
           ["issues for a scope that has expired"
            #(expiring (target) (fn [at] (if (= (Instant/ofEpochMilli 0) at) (.plusSeconds (Instant/now) 60) at)))
            #{:check/invalid-scope-refused}]
           ["takes an expiry that can be changed"
            #(answering (target) {:ask (fn [{:scope/keys [expires-at] :as scope}]
                                         (cond-> scope
                                           expires-at (assoc :scope/expires-at (Instant/ofEpochMilli (inst-ms expires-at)))))})
            #{:check/invalid-scope-refused}]
           ["cannot answer for a scope that is not one"
            #(answering (target) {:issue (fn [c] (if (:credential/id c) c (anomaly/anomaly :unavailable "down" {})))})
            #{:check/invalid-scope-refused}]
           ["issues a credential for any scope"
            #(answering (target) {:issue (fn [c] (if (:credential/id c) c {:credential/id "any"}))})
            #{:check/invalid-scope-refused}]
           ["cannot be reached"
            #(let [t (target)] ((:disconnect! t)) t)
            (disj every-check :check/invalid-scope-refused)]
           ["issues to whoever asks first for a run" #(giving-others (target) nil?) #{:check/issue-refused-to-others}]
           ["issues to anyone for a run that is known" #(giving-others (target) some?) #{:check/issue-refused-to-others}]
           ["throws" #(throw (ex-info "down" {})) every-check]]]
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
  (is (= #{:check/other-host-refused :check/expired-credential-refused
           :check/unconfirmed-revocation-is-uncertain :check/issue-refused-to-others}
         (:check/unrun (outcomes #(dissoc (target) :other-host :await-expiry! :disconnect! :issue-as-other!))))))

(deftest ^{:stratum 2} evidence-holds-no-credential-test
  (testing "given a registry whose every secret is one known text, and which answers a revocation with it → no result quotes it"
    (let [known #(answering (target) {:issue (fn [c] (cond-> c (:credential/id c) (assoc :credential/secret "SECRET")))
                                      :revoke (constantly {:revocation/status "SECRET"})})]
      (is (not (str/includes? (pr-str (sut/run-conformance {:make-target known})) "SECRET"))))))
