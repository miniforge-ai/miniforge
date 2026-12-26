;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.store-targets
  "Targets for the artifact store fixture's tests: its checks, its
   outcomes, a store that keeps every promise, and ones whose answers are
   changed."
  (:require
   [ai.miniforge.artifact.interface :as sut]
   [ai.miniforge.artifact.interface.protocols.artifact-store :as p]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} checks
  "Every check the fixture runs."
  #{:check/unsaved-artifact-absent :check/artifacts-read-back :check/save-replaces-all-but-links
    :check/queries-find-what-matches :check/links-listed-on-both-sides :check/refused-link-changes-nothing
    :check/changes-outlive-the-store :check/lost-change-is-not-confirmed :check/save-refused-to-others})

(defn ^{:stratum 0} outcomes
  "The checks each target from `make-target` gave each outcome."
  [make-target]
  (update-vals (group-by :check/outcome (sut/run-store-conformance {:make-target make-target}))
               #(set (map :check/id %))))

(defn ^{:stratum 0} joined-links
  "`artifact` with the links `stored` has before its own, as `combine`
   gives them: each once, unless told otherwise."
  ([stored artifact] (joined-links (comp vec distinct) stored artifact))
  ([combine stored artifact]
   (reduce (fn [a field] (assoc a field (combine (concat (get stored field) (get artifact field)))))
           artifact [:artifact/parents :artifact/children])))

(defn ^{:stratum 0} matches? [criteria artifact]
  (every? (fn [[k v]] (= v (get artifact k))) criteria))

(defn ^{:stratum 0} add-link
  "`artifact` with `id` in its links `field`, once."
  [artifact field id]
  (update artifact field #(vec (distinct (conj (vec %) id)))))

(defn ^{:stratum 0} answering
  "`store`, whose calls named in `via` are answered by the function there,
   given the store and the call's arguments."
  [store via]
  (let [call (fn [op f & args] (apply (get via op f) store args))]
    (reify p/ArtifactStore
      (save [_ artifact] (call :save p/save artifact))
      (load-artifact [_ id] (call :load p/load-artifact id))
      (query [_ criteria] (call :query p/query criteria))
      (link [_ parent child] (call :link p/link parent child))
      (close [_] (call :close p/close)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} relate!
  "Add `other` to the links `field` of the artifact saved under `id` in
   `store`, when there is one."
  [store id field other]
  (when-let [held (p/load-artifact store id)]
    (p/save store (add-link held field other))))

(defn ^{:stratum 1} map-store
  "A store over `held`, an atom holding artifacts by id, which keeps every
   promise. Cut off, as `down?` says, its saves throw."
  [held down?]
  (reify p/ArtifactStore
    (save [_ {:artifact/keys [id] :as artifact}]
      (when @down? (throw (ex-info "storage is down" {})))
      (swap! held update id joined-links artifact)
      id)
    (load-artifact [_ id] (get @held id))
    (query [_ criteria] (filterv (partial matches? criteria) (vals @held)))
    (link [_ parent child]
      (let [linked? (and (not= parent child) (every? @held [parent child]))]
        (when linked?
          (swap! held #(-> %
                           (update parent add-link :artifact/children child)
                           (update child add-link :artifact/parents parent))))
        linked?))
    (close [_] true)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} target
  "A target over a new `map-store`, whose stores' answers `via` changes."
  [via]
  (let [held (atom {})
        down? (atom false)]
    {:open #(answering (map-store held down?) via)
     :disconnect! #(reset! down? true)
     :save-as-other! (constantly sut/save-refused)}))

(defn ^{:stratum 2} saving-by
  "A target that stores what `join` makes of the artifact stored and the
   one saved."
  [join]
  (let [held (atom {})
        save (fn [_ {:artifact/keys [id] :as artifact}] (swap! held update id join artifact) id)]
    {:open #(answering (map-store held (atom false)) {:save save})}))

(defn ^{:stratum 2} keeping
  "A target that keeps for the next store it opens what `join` makes of the
   artifact kept and the one saved, and every link that `link` made."
  [join]
  (let [[held down?] [(atom {}) (atom false)]]
    {:open #(answering (map-store (atom @held) down?)
                       {:save (fn [store {:artifact/keys [id] :as artifact}]
                                (swap! held update id join artifact)
                                (p/save store artifact))
                        :link (fn [store parent child]
                                (p/link (map-store held down?) parent child)
                                (p/link store parent child))})}))

(defn ^{:stratum 2} by-seen
  "A target whose stores save, link and query as `faults` says. It is given
   the atom that holds the artifacts, and `unseen?`: whether the store has
   neither saved nor loaded the artifact held under an id."
  [faults]
  (let [held (atom {})
        noting (fn [seen f id-of]
                 (fn [store given] (let [answer (f store given)] (swap! seen conj (id-of given)) answer)))
        store-with (fn [seen]
                     (let [answers (faults held #(and (get @held %) (not (@seen %))))]
                       (answering (map-store held (atom false))
                                  (assoc answers
                                         :save (noting seen (get answers :save p/save) :artifact/id)
                                         :load (noting seen p/load-artifact identity)))))]
    {:open #(store-with (atom #{}))}))
