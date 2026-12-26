;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.store-conformance-test
  "The artifact store fixture: a store that keeps every promise passes each
   check, and each broken one fails the checks that cover its fault, and no
   others."
  (:require
   [ai.miniforge.artifact.interface :as sut]
   [ai.miniforge.artifact.interface.protocols.artifact-store :as p]
   [ai.miniforge.artifact.store-targets :as tg :refer [checks outcomes relate! target]]
   [clojure.set :as set]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} hook-checks
  "The checks that need a hook."
  #{:check/lost-change-is-not-confirmed :check/save-refused-to-others})

(def ^{:private true :stratum 0} find-checks
  "The checks that a wrong answer to every query fails."
  #{:check/queries-find-what-matches :check/changes-outlive-the-store})

(def ^{:private true :stratum 0} list-checks
  "The checks that a wrong list of links fails."
  #{:check/save-replaces-all-but-links :check/links-listed-on-both-sides :check/refused-link-changes-nothing
    :check/changes-outlive-the-store :check/save-refused-to-others :check/artifacts-read-back})

(def ^{:private true :stratum 0} secret
  "What no result may repeat."
  "canary-secret")

(def ^{:private true :stratum 0} older
  "An artifact that a target holds before the checks."
  {:artifact/id (random-uuid) :artifact/type :code :artifact/version "1.0.0" :artifact/children [(random-uuid)]})

(defn- ^{:stratum 0} throwing
  "A store's call that throws, whatever it is given."
  [& _]
  (throw (ex-info "storage is down" {})))

(defn- ^{:stratum 0} linking
  "A target whose stores link, and then do `also` with the parent and the
   child, whatever the answer was."
  [also]
  (target {:link (fn [store parent child]
                   (let [answer (p/link store parent child)] (also store parent child) answer))}))

(defn- ^{:stratum 0} querying
  "A target whose stores answer `change` of what they find."
  [change]
  (target {:query (comp change p/query)}))

(defn- ^{:stratum 0} listing
  "A target whose stores answer `change` of the links `field` of what they
   load, when it lists any."
  [field change]
  (let [relist (fn [found] (cond-> found (seq (get found field)) (update field change)))]
    (target {:load (comp relist p/load-artifact)})))

(defn- ^{:stratum 0} clearing-refused
  "A target whose stores forget the links of what they refuse to link."
  []
  (let [refused (atom #{})]
    (target {:link (fn [store & pair]
                     (or (apply p/link store pair)
                         (do (swap! refused into pair) false)))
             :load (fn [store id]
                     (cond-> (p/load-artifact store id)
                       (@refused id) (dissoc :artifact/parents :artifact/children)))})))

(defn- ^{:stratum 0} hiding-saved-links
  "A target whose stores list no link a save gave next to one `link` made."
  []
  (let [saved (atom #{})
        linked (fn [ids] (vec (or (seq (remove @saved ids)) ids)))]
    (target {:save (fn [store {:artifact/keys [parents children] :as artifact}]
                     (swap! saved into (concat parents children))
                     (p/save store artifact))
             :load (fn [store id]
                     (some-> (p/load-artifact store id) (update :artifact/parents linked) (update :artifact/children linked)))})))

(defn- ^{:stratum 0} typed-as-first
  "`artifact` with the links of both, and the type and version `stored` has."
  [stored artifact]
  (merge (tg/joined-links stored artifact) (select-keys stored [:artifact/type :artifact/version])))

(defn- ^{:stratum 0} over-links
  "What a store keeps when each save drops the links that `link` made."
  []
  (let [saves (atom {})]
    (fn [_ {:artifact/keys [id] :as artifact}] (get (swap! saves update id tg/joined-links artifact) id))))

(defn- ^{:stratum 0} keeping-on-save
  "A target that keeps for the next store it opens what each save left."
  []
  (let [held (atom {})
        save (fn [store a] (let [id (p/save store a)] (swap! held assoc id (p/load-artifact store id)) id))]
    {:open #(tg/answering (tg/map-store (atom @held) (atom false)) {:save save})}))

(defn- ^{:stratum 0} holding
  "A target that holds `artifact`, and whose stores load the first and
   find all of the artifacts that `change` makes of it."
  [{:artifact/keys [id] :as artifact} change]
  (let [changed (partial mapcat #(if (= id (:artifact/id %)) (change %) [%]))
        {:keys [open] :as made} (target {:load (comp first changed vector p/load-artifact) :query (comp vec changed p/query)})]
    (p/save (open) artifact)
    made))

(defn- ^{:stratum 0} open-to-others
  "A target that saves another identity's artifacts as its own."
  []
  (let [{:keys [open] :as made} (target {})]
    (assoc made :save-as-other! #(p/save (open) %))))

(defn- ^{:stratum 0} linked-by-others
  "A target that refuses another identity's save, but takes its links."
  []
  (let [{:keys [open] :as made} (target {})
        link! (fn [{:artifact/keys [id parents]}]
                (some-> (p/load-artifact (open) id) (assoc :artifact/parents parents) (->> (p/save (open))))
                sut/save-refused)]
    (assoc made :save-as-other! link!)))

(def ^{:private true :stratum 0} link-fields
  "The fields that hold an artifact's links."
  [:artifact/parents :artifact/children])

(defn- ^{:stratum 0} saving-over-earlier
  "A target whose stores' answers `via` changes. It is given the atom that
   holds the artifacts, and one of those the store saved over artifacts
   that were there when it opened."
  [via]
  (let [held (atom {})
        store-with (fn [earlier saved]
                     (tg/answering (tg/map-store held (atom false))
                                   (assoc (via held saved)
                                          :save (fn [store {:artifact/keys [id] :as artifact}]
                                                  (when (get earlier id) (swap! saved assoc id artifact))
                                                  (p/save store artifact)))))]
    {:open #(store-with @held (atom {}))}))

(defn- ^{:stratum 0} silent-when-unchanged
  "A target whose stores close with nil when nothing was saved in them."
  []
  (let [changed (atom #{})]
    (target {:save (fn [store a] (swap! changed conj store) (p/save store a))
             :close (fn [store] (when (@changed store) (p/close store)))})))

(defn- ^{:stratum 0} joining-seen-links
  "A target whose stores drop the links in `fields` of an artifact they
   save over and have neither saved nor loaded before. `fields` is given
   the artifact saved."
  [fields]
  (tg/by-seen (fn [held unseen?]
                {:save (fn [store {:artifact/keys [id] :as artifact}]
                         (when (unseen? id) (swap! held update id #(apply dissoc % (fields artifact))))
                         (p/save store artifact))})))

(defn- ^{:stratum 0} linking-seen
  "A target whose stores, when they link, drop the links `field` of the
   artifact `end` picks from the pair, when they have neither saved nor
   loaded it before."
  [end field]
  (tg/by-seen (fn [held unseen?]
                {:link (fn [store & pair]
                         (when (unseen? (end pair)) (swap! held update (end pair) dissoc field))
                         (apply p/link store pair))})))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} no-detail-holds-what-a-store-answers-test
  (doseq [[given make-target] {"an artifact with a secret in it"
                               #(target {:save (fn [store a] (p/save store (assoc a :artifact/content secret)))})
                               "a store that answers each call with a secret"
                               #(target {:save (constantly secret) :load (constantly {:artifact/content secret})
                                         :query (constantly [secret]) :link (constantly secret) :close (constantly secret)})}]
    (testing (str "given " given " → no result repeats it")
      (is (not (str/includes? (pr-str (sut/run-store-conformance {:make-target make-target})) secret))))))

(deftest ^{:stratum 1} each-store-is-closed-once-test
  (doseq [[given via hooks] [["keeps its promises" {} {}]
                             ["throws from a save" {:save throwing} {}]
                             ["throws from a link" {:link throwing} {}]
                             ["cannot be cut off" {} {:disconnect! throwing}]
                             ["fails an assertion when cut off" {} {:disconnect! #(throw (AssertionError. "still there"))}]]]
    (testing (str "given a store that " given " → each one a check opens is closed, once")
      (let [[opened closed] [(atom 0) (atom [])]
            close (fn [store] (swap! closed conj store) (p/close store))]
        (outcomes #(-> (target (assoc via :close close)) (update :open (fn [open] (fn [] (swap! opened inc) (open)))) (merge hooks)))
        (is (= {1 @opened} (frequencies (vals (frequencies @closed)))))))))

(deftest ^{:stratum 1} a-store-that-keeps-its-promises-passes-test
  (testing "given every hook → each check passes"
    (is (= {:check/passed checks} (outcomes #(target {})))))
  (testing "given an artifact that was there before → each check passes"
    (is (= {:check/passed checks} (outcomes #(holding older vector)))))
  (testing "given no hooks → the checks that need one are unrun"
    (is (= {:check/passed (set/difference checks hook-checks) :check/unrun hook-checks}
           (outcomes #(select-keys (target {}) [:open]))))))

(def ^{:private true :stratum 1} broken
  "Stores broken in one way each: the fault, a target with it, and the
   checks it must fail."
  [["loads an empty artifact where there is none" #(target {:load (comp (fn [a] (or a {})) p/load-artifact)})
    #{:check/unsaved-artifact-absent :check/refused-link-changes-nothing :check/save-refused-to-others}]
   ["finds one that no query names" #(querying (fn [found] (conj found {:artifact/id (random-uuid) :artifact/type :other})))
    (conj find-checks :check/unsaved-artifact-absent)]
   ["finds one it does not hold" #(querying (fn [found] (into found (map (fn [a] (assoc a :artifact/id (random-uuid)))) (take 1 found))))
    find-checks]
   ["finds one artifact twice" #(querying (fn [found] (into found (take 1 found)))) find-checks]
   ["finds one twice that it held before" #(holding older (partial repeat 2)) #{:check/queries-find-what-matches}]
   ["lists links in a set for one that it held before" #(holding older (fn [a] [(update a :artifact/children set)]))
    #{:check/queries-find-what-matches}]
   ["lists a link twice for one that it held before" #(holding older (fn [a] [(update a :artifact/children (fn [ids] (into ids ids)))]))
    #{:check/queries-find-what-matches}]
   ["finds ids alone" #(querying (partial mapv (fn [a] (select-keys a [:artifact/id])))) find-checks]
   ["finds artifacts without their content" #(querying (partial mapv (fn [a] (dissoc a :artifact/content)))) find-checks]
   ["finds artifacts without their children" #(querying (partial mapv (fn [a] (dissoc a :artifact/children))))
    #{:check/changes-outlive-the-store}]
   ["finds a sequence, not a vector" #(querying seq) (conj find-checks :check/unsaved-artifact-absent)]
   ["queries by type alone" #(target {:query (fn [store criteria] (p/query store (select-keys criteria [:artifact/type])))})
    #{:check/queries-find-what-matches}]
   ["returns the artifact from a save" #(target {:save (fn [store artifact] (p/save store artifact) artifact)})
    #{:check/artifacts-read-back :check/save-replaces-all-but-links :check/changes-outlive-the-store}]
   ["returns nothing from a save that replaces"
    #(target {:save (fn [store a] (let [held (p/load-artifact store (:artifact/id a)) id (p/save store a)] (when-not held id)))})
    #{:check/save-replaces-all-but-links :check/changes-outlive-the-store}]
   ["drops a field that is nil" #(target {:save (fn [store a] (p/save store (into {} (filter val) a)))}) #{:check/artifacts-read-back}]
   ["keeps fields a save no longer has" #(target {:save (fn [store a] (p/save store (merge (p/load-artifact store (:artifact/id a)) a)))})
    #{:check/save-replaces-all-but-links :check/changes-outlive-the-store}]
   ["drops an artifact's own links" #(target {:save (fn [store a] (p/save store (dissoc a :artifact/parents)))}) list-checks]
   ["lists a link twice" #(listing :artifact/children (fn [ids] (into ids ids))) list-checks]
   ["lists a link twice that its first save gave twice" #(tg/saving-by (fn [stored a] (if stored (tg/joined-links stored a) a)))
    #{:check/artifacts-read-back}]
   ["loses the parents of an artifact it had not read when a save replaces it" #(joining-seen-links (constantly [:artifact/parents]))
    #{:check/changes-outlive-the-store}]
   ["loses the children of an artifact it had not read when a save replaces it" #(joining-seen-links (constantly [:artifact/children]))
    #{:check/changes-outlive-the-store}]
   ["loses the links of an artifact it had not read when a save gives none"
    #(joining-seen-links (fn [a] (remove (partial contains? a) link-fields))) #{:check/changes-outlive-the-store}]
   ["puts the links a save names in place of those of an artifact it had not read"
    #(joining-seen-links (fn [a] (filter (partial contains? a) link-fields))) #{:check/changes-outlive-the-store}]
   ["keeps the version of an artifact it had not read when a save replaces it"
    #(tg/by-seen (fn [held unseen?]
                   {:save (fn [store {:artifact/keys [id] :as artifact}]
                            (p/save store (cond-> artifact (unseen? id) (merge (select-keys (get @held id) [:artifact/version])))))}))
    #{:check/changes-outlive-the-store}]
   ["loses the parents of a parent it had not read when it links it" #(linking-seen first :artifact/parents) #{:check/changes-outlive-the-store}]
   ["loses the children of a parent it had not read when it links it" #(linking-seen first :artifact/children) #{:check/changes-outlive-the-store}]
   ["loses the parents of a child it had not read when it links it" #(linking-seen second :artifact/parents) #{:check/changes-outlive-the-store}]
   ["loses the children of a child it had not read when it links it" #(linking-seen second :artifact/children) #{:check/changes-outlive-the-store}]
   ["does not say that it linked artifacts it had not read"
    #(tg/by-seen (fn [_ unseen?] {:link (fn [store & pair] (let [new? (some unseen? pair)] (and (apply p/link store pair) (not new?))))}))
    #{:check/changes-outlive-the-store}]
   ["finds no artifact it had not read"
    #(tg/by-seen (fn [_ unseen?] {:query (fn [store criteria] (vec (remove (comp unseen? :artifact/id) (p/query store criteria))))}))
    #{:check/changes-outlive-the-store}]
   ["loses the links of an earlier artifact when closed, if a save named others"
    #(saving-over-earlier (fn [held saved] {:close (fn [_] (swap! held merge (into {} (filter (comp :artifact/parents val)) @saved)) true)}))
    #{:check/changes-outlive-the-store}]
   ["shows an earlier artifact it saved without its links until it is closed"
    #(saving-over-earlier (fn [_ saved] {:load (fn [store id] (or (get @saved id) (p/load-artifact store id)))}))
    #{:check/changes-outlive-the-store}]
   ["does not say whether it kept a save over an earlier artifact"
    #(saving-over-earlier (fn [_ saved] {:close (fn [_] (empty? @saved))})) #{:check/changes-outlive-the-store}]
   ["lists a link twice that two saves gave" #(tg/saving-by (partial tg/joined-links vec))
    #{:check/artifacts-read-back :check/save-replaces-all-but-links :check/links-listed-on-both-sides :check/changes-outlive-the-store}]
   ["puts the links a save names in place of those it has"
    #(tg/saving-by (fn [stored a] (merge (select-keys stored [:artifact/parents :artifact/children]) a)))
    #{:check/artifacts-read-back :check/save-replaces-all-but-links :check/links-listed-on-both-sides :check/changes-outlive-the-store}]
   ["hides the links a save gave behind those it linked" hiding-saved-links
    #{:check/links-listed-on-both-sides :check/changes-outlive-the-store}]
   ["loses the links when a save gives none"
    #(tg/saving-by (fn [stored a] (cond->> a (or (:artifact/parents a) (:artifact/children a)) (tg/joined-links stored))))
    #{:check/links-listed-on-both-sides :check/changes-outlive-the-store}]
   ["lists links in a set" #(listing :artifact/children set) list-checks]
   ["shows a link on the parent's side alone" #(listing :artifact/parents empty) list-checks]
   ["lists one child of several" #(listing :artifact/children (partial into [] (take 1)))
    #{:check/links-listed-on-both-sides :check/changes-outlive-the-store}]
   ["lists one parent of several" #(listing :artifact/parents (partial into [] (take 1)))
    #{:check/save-replaces-all-but-links :check/links-listed-on-both-sides :check/changes-outlive-the-store}]
   ["links a missing child to its parent" #(linking (fn [store parent child] (relate! store parent :artifact/children child)))
    #{:check/refused-link-changes-nothing}]
   ["links a missing parent to its child" #(linking (fn [store parent child] (relate! store child :artifact/parents parent)))
    #{:check/refused-link-changes-nothing}]
   ["loses the links of what it refuses to link" clearing-refused #{:check/refused-link-changes-nothing}]
   ["says it linked what it refused" #(target {:link (comp (constantly true) p/link)}) #{:check/refused-link-changes-nothing}]
   ["does not say whether it kept its changes" #(target {:close (constantly nil)}) #{:check/changes-outlive-the-store}]
   ["does not say that it had no changes to keep" silent-when-unchanged #{:check/changes-outlive-the-store}]
   ["says it kept a save it lost" #(target {:save (fn [store a] (try (p/save store a) (catch Exception _ (:artifact/id a))))})
    #{:check/lost-change-is-not-confirmed}]
   ["cannot be cut off" #(assoc (target {}) :disconnect! throwing) #{:check/lost-change-is-not-confirmed}]
   ["loses its artifacts when closed" #(tg/keeping (constantly nil)) #{:check/changes-outlive-the-store}]
   ["loses a replacement when closed" #(tg/keeping (fn [stored a] (or stored a))) #{:check/changes-outlive-the-store}]
   ["loses the links that saves gave when closed"
    #(tg/keeping (fn [stored a] (tg/joined-links stored (dissoc a :artifact/parents :artifact/children)))) #{:check/changes-outlive-the-store}]
   ["keeps its first type and version" #(tg/saving-by typed-as-first)
    #{:check/save-replaces-all-but-links :check/changes-outlive-the-store}]
   ["has its first type and version back when closed" #(tg/keeping typed-as-first) #{:check/changes-outlive-the-store}]
   ["loses its links to a later save when closed" #(tg/keeping (over-links)) #{:check/changes-outlive-the-store}]
   ["loses a link made after the last save when closed" keeping-on-save #{:check/changes-outlive-the-store}]
   ["takes another identity's saves" open-to-others #{:check/save-refused-to-others}]
   ["takes the links of a save it refuses to another identity" linked-by-others #{:check/save-refused-to-others}]])

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} each-broken-store-fails-the-checks-of-its-fault-test
  (doseq [[fault make-target failing] broken]
    (testing (str "given a store that " fault " → it fails the checks of that, and no others")
      (is (= failing (:check/failed (outcomes make-target)))))))
