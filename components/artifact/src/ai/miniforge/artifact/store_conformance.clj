;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.store-conformance
  "The checks every artifact store must pass (hosting-target contract, need
   3): what `interface.protocols.artifact-store` promises, and refusal of
   other identities. Each check uses artifacts of its own, so a target may
   hold others."
  (:require
   [ai.miniforge.artifact.interface.protocols.artifact-store :as p]
   [ai.miniforge.artifact.publication-conformance.trial :as publication]
   [ai.miniforge.artifact.store-conformance.trial :as t]
   [ai.miniforge.conformance.interface :as conformance]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} unsaved-absent
  "An id nothing is saved under loads as nil and is found by no query."
  [{:keys [open]}]
  (t/using open
           (fn [store]
             (let [{:artifact/keys [id] :as artifact} (t/artifact {})
                   detail {:nothing? (nil? (p/load-artifact store id)) :found (t/found store {:artifact/id id} [artifact])}]
               [(= {:nothing? true :found [0]} detail) detail]))))

(defn ^{:stratum 0} read-back
  "A save returns the artifact's id, and the artifact loads as it was
   saved, one with a nil field included. A link that a save gives twice is
   listed once."
  [{:keys [open]}]
  (t/using open
           (fn [store]
             (let [links {:artifact/parents [(random-uuid)] :artifact/children [(random-uuid)]}
                   artifacts [(t/artifact {}) (t/artifact {:artifact/content nil}) (t/artifact links)]
                   linked-twice (update artifacts 2 #(merge-with into % links))
                   ids? (= (map :artifact/id artifacts) (t/saved-ids store linked-twice))
                   detail {:ids? ids? :read? (mapv (partial t/holds? store) artifacts)}]
               [(= {:ids? true :read? [true true true]} detail) detail]))))

(defn ^{:stratum 0} save-replaces
  "A second save returns the id too, and replaces the artifact, a field it
   no longer has included. Its links are the ones either save gave it, one
   that both gave listed once."
  [{:keys [open]}]
  (t/using open
           (fn [store]
             (let [[parent-1 parent-2 parent-3 child] (repeatedly random-uuid)
                   before (t/artifact {:artifact/type :spec :artifact/version "0.1.0" :artifact/metadata {:language :clojure}
                                       :artifact/parents [parent-1 parent-2] :artifact/children [child]})
                   after (t/artifact {:artifact/id (:artifact/id before) :artifact/content "again"
                                      :artifact/parents [parent-2 parent-3]})
                   merged (assoc after :artifact/parents [parent-1 parent-2 parent-3] :artifact/children [child])
                   ids? (= (repeat 2 (:artifact/id before)) (t/saved-ids store [before after]))
                   detail {:ids? ids? :replaced? (t/holds? store merged)}]
               [(= {:ids? true :replaced? true} detail) detail]))))

(defn ^{:stratum 0} queries-match
  "A query finds each artifact whose fields equal all that it names, once
   and whole, and no other. One that names none finds every artifact."
  [{:keys [open]}]
  (t/using open
           (fn [store]
             (let [artifacts [(t/artifact {}) (t/artifact {:artifact/type :spec}) (t/artifact {:artifact/version "2.0.0"})]
                   _ (t/saved-ids store artifacts)
                   queries [[{} [1 1 1]]
                            [{:artifact/id (:artifact/id (first artifacts))} [1 0 0]]
                            [{:artifact/type :code} [1 0 1]]
                            [{:artifact/version "1.0.0"} [1 1 0]]
                            [{:artifact/type :code :artifact/version "2.0.0"} [0 0 1]]
                            [{:artifact/type :spec :artifact/version "2.0.0"} [0 0 0]]]
                   found (mapv (fn [[criteria _]] (t/found store criteria artifacts)) queries)]
               [(= (map peek queries) found) {:found found}]))))

(defn ^{:stratum 0} links-both-sides
  "A link is added to those its parent and its child list, once each, the
   ones a save gave included. Linking two again changes nothing, and nor
   does saving the artifacts again as they were before the links."
  [{:keys [open]}]
  (t/using open
           (fn [store]
             (let [artifacts (map t/artifact [{:artifact/children [(random-uuid)]} {} {:artifact/parents [(random-uuid)]} {}])
                   [parent-1 parent-2 child-1 child-2] (map :artifact/id artifacts)
                   _ (t/saved-ids store artifacts)
                   pairs [[parent-1 child-1] [parent-1 child-2] [parent-2 child-1] [parent-1 child-1]]
                   linked (mapv (fn [[parent child]] (true? (p/link store parent child))) pairs)
                   links [{:artifact/children [child-1 child-2]} {:artifact/children [child-1]}
                          {:artifact/parents [parent-1 parent-2]} {:artifact/parents [parent-1]}]
                   all-listed (fn [] (mapv #(t/holds? store (merge-with into %1 %2)) artifacts links))
                   listed (all-listed)
                   _ (t/saved-ids store artifacts)
                   detail {:linked linked :listed listed :saved-again (all-listed)}]
               [(every? (partial every? true?) (vals detail)) detail]))))

(defn ^{:stratum 0} refused-link
  "A link to an artifact that is not saved, from one, or from an artifact
   to itself is refused, and changes nothing, the links there included."
  [{:keys [open]}]
  (t/using open
           (fn [store]
             (let [linked {:artifact/parents [(random-uuid)] :artifact/children [(random-uuid)]}
                   {:artifact/keys [id] :as artifact} (t/artifact linked)
                   _ (t/saved-ids store [artifact])
                   missing (random-uuid)
                   pairs [[id missing] [missing id] [id id]]
                   refused (mapv (fn [[parent child]] (false? (p/link store parent child))) pairs)
                   detail {:refused refused :kept? (t/holds? store artifact) :missing? (nil? (p/load-artifact store missing))}]
               [(= {:refused [true true true] :kept? true :missing? true} detail) detail]))))

(defn- ^{:stratum 0} changed-first
  "Make `change` first thing in a store opened over its target. Whether it
   gives `answer`, and that store then holds each of `expected`, closes,
   and leaves them so for the next one."
  [open {:keys [change answer expected]}]
  (let [held? (fn [store] (every? (partial t/holds? store) expected))
        [[answered held] closed] (t/closing (open) (fn [store] [(= answer (change store)) (held? store)]))]
    [answered held (true? closed) (t/using open held?)]))

(defn ^{:stratum 0} lost-change-told
  "A store cut off from its storage does not say it kept a save: the save
   throws, or `close` does not return true. Nil when the target has no
   `disconnect!`."
  [{:keys [open disconnect!]}]
  (when disconnect!
    (let [cut-off? (volatile! false)
          cut-off-save (fn [store]
                         (disconnect!)
                         (vreset! cut-off? true)
                         (p/save store (t/artifact {})))
          ;; Plain try (dewey 211, exemption 1): this component has no
          ;; slingshot dependency.
          confirmed? (try
                       (true? (peek (t/closing (open) cut-off-save)))
                       (catch Exception e
                         (if @cut-off? false (throw e))))]
      [(not confirmed?) {:confirmed? confirmed?}])))

(defn ^{:stratum 0} others-refused
  "Another identity can neither replace an artifact, nor add to its links,
   nor save one. Nil when the target has no `save-as-other!`."
  [{:keys [open save-as-other!]}]
  (when save-as-other!
    (let [[artifact unsaved others] (repeatedly #(t/artifact {:artifact/parents [(random-uuid)] :artifact/children [(random-uuid)]}))
          _ (t/using open #(p/save % artifact))
          answers (mapv save-as-other! [(assoc others :artifact/id (:artifact/id artifact) :artifact/content "other") unsaved])]
      (t/using open
               (fn [store]
                 (let [detail {:refused? (mapv #(= publication/refused %) answers)
                               :kept? (t/holds? store artifact)
                               :unsaved? (nil? (p/load-artifact store (:artifact/id unsaved)))}]
                   [(= {:refused? [true true] :kept? true :unsaved? true} detail) detail]))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} changes-outlive-the-store
  "Once `close` returns true, a store opened next has the last save of
   each artifact and every link, whether a save or `link` gave it, before
   the last save or after, and its queries find them, before it loads any.
   It has no changes to keep, so its own `close` returns true too. The
   first thing a store does may be to save or link one (`changed-first`)."
  [{:keys [open]}]
  (let [[ancestor child-1 child-2 descendant] (repeatedly random-uuid)
        [parent child late] (map (comp t/artifact (partial merge {:artifact/type :spec}))
                                 [{:artifact/parents [ancestor]} {:artifact/children [child-2]} {:artifact/children [descendant]}])
        replaced (assoc child :artifact/type :code :artifact/version "0.1.0" :artifact/content "before"
                        :artifact/metadata {:language :clojure} :artifact/children [child-1])
        [parent-id child-id late-id] (map :artifact/id [parent child late])
        kept [(assoc parent :artifact/children [child-id])
              (assoc child :artifact/parents [parent-id] :artifact/children [child-1 child-2 late-id])
              (assoc late :artifact/parents [child-id])]
        [linked closed] (t/closing (open)
                                   (fn [store]
                                     (t/saved-ids store [parent replaced child late])
                                     (let [before (p/link store parent-id child-id)]
                                       (t/saved-ids store [parent child])
                                       [before (p/link store child-id late-id)])))
        [seen closed-again] (t/closing (open)
                                       (fn [reopened]
                                         (let [found (t/found reopened {:artifact/type :spec} kept)]
                                           {:found found :held (mapv (partial t/holds? reopened) kept)})))
        detail (assoc seen :linked (mapv true? linked) :closed (mapv true? [closed closed-again])
                      :first (mapv (partial changed-first open) (t/first-changes kept)))]
    [(= {:linked [true true] :closed [true true] :held [true true true] :found [1 1 1] :first (repeat 3 [true true true true])} detail) detail]))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run
  [{:keys [make-target]}]
  (conformance/run [[:check/unsaved-artifact-absent unsaved-absent]
                    [:check/artifacts-read-back read-back]
                    [:check/save-replaces-all-but-links save-replaces]
                    [:check/queries-find-what-matches queries-match]
                    [:check/links-listed-on-both-sides links-both-sides]
                    [:check/refused-link-changes-nothing refused-link]
                    [:check/changes-outlive-the-store changes-outlive-the-store]
                    [:check/lost-change-is-not-confirmed lost-change-told]
                    [:check/save-refused-to-others others-refused]]
                   make-target))

(comment (run {:make-target (constantly {})}))
