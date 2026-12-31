;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.delegated-child-fixtures
  "Start a real delegated child and retain its signed terminal event."
  (:require [ai.miniforge.control-plane.interface.workflow-child :as child]
            [ai.miniforge.control-plane.workflow-identity-fixtures :as fixture]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [clojure.test :refer [is]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} complete! [directory controller owner]
  (let [id (:workflow/id owner)
        store (journal/open! directory controller id 1 (constantly owner))
        draft {:workflow/id id :scope/type :workflow :event/type :workflow/completed
               :event/timestamp (java.util.Date.) :event/id (random-uuid)
               :event/version "1.0.0" :message "Completed"
               :workflow/duration-ms 1 :workflow/evidence-bundle-id (random-uuid)}]
    (try+
      (let [receipt (journal/append! store controller owner draft)]
        (is (journal/verified? controller owner receipt))
        {:owner owner :receipt receipt})
      (finally (journal/close! store)))))

(defn ^{:stratum 0} delegate! [{:keys [host actor parent stopped?]} directory id intent definition]
  (let [ticket (atom nil)
        link (atom nil)
        child-stop (ref false)
        resolve! (fn [r a] (-> (fixture/resolution r a)
                               (assoc-in [:inputs :workflow/intent] intent)
                               (assoc-in [:inputs :workflow/definition] definition)))
        prepare! (fn [p owner _ _]
                   (is (= [p owner] (take 2 @link)))
                   (is (= intent (:workflow/intent (last @link))))
                   (fn [] owner))
        ports (-> host
                  (assoc-in [:controller :resolve-inputs] resolve!)
                  (assoc :directory (constantly directory)
                         :stop-flag (fn [run] (if (= id run) child-stop stopped?))
                         :read-parent! (fn [a run] (when (= [a run] [actor id]) parent))
                         :authorize-delegation? (fn [a p _ claims] (= [actor parent id] [a p (:workflow/id claims)]))
                         :consume-child! (fn [a p s] (compare-and-set! ticket nil [a p s]))
                         :retain-child-start! (fn [p owner event] (compare-and-set! link nil [p owner event]))
                         :prepare-child! prepare!))]
    ((child/launcher ports) {:workflow/id id} actor)))

(comment ::delegated-child-fixture)
