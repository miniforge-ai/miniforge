;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.full-stop-schema
  "N8 critical control inputs. No caller-supplied roles, grants, approval counts or provider operations."
  (:require [clojure.string :as str]
            [malli.core :as m])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} text [:and :string [:fn #(not (str/blank? %))]])

(def ^{:stratum 0 :private true} instant [:fn #(instance? Instant %)])

(def ^{:stratum 0 :private true} digest [:re #"\A[0-9a-f]{64}\z"])

(defn- ^{:stratum 0} flags [permissions]
  (into [:map {:closed true}] (map #(vector % :boolean)) permissions))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1 :private true} requester
  [:map {:closed true} [:principal text] [:listener-id :uuid] [:capability [:= :control]]])

(def ^{:stratum 1 :private true} target
  [:map {:closed true} [:target-type [:= :workflow]] [:target-id :uuid]
   [:target-context [:map {:closed true} [:workflow/identity-digest digest]]]])

(def ^{:stratum 1 :private true} permissions
  [:map {:closed true}
   [:workflows (flags [:pause :resume :retry :cancel :rollback :force-complete :full-stop])]
   [:agents (flags [:quarantine :adjust-budget :inject-context])]
   [:fleet (flags [:emergency-stop :drain :scale])]
   [:approvals (flags [:gate-override :budget-escalation])]])

(def ^{:stratum 1 :private true} constraints
  [:map {:closed true}
   [:workflow-patterns [:vector {:min 1} text]]
   [:time-windows [:vector {:min 1} [:map {:closed true} [:start instant] [:end instant]]]]
   [:require-mfa? :boolean]])

(def ^{:stratum 1} valid-votes?
  (m/validator [:vector [:map {:closed true} [:principal text] [:timestamp instant] [:decision [:= :approved]]]]))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} valid-action?
  (m/validator [:map {:closed true}
                [:action/id :uuid] [:action/type [:= :full-stop]] [:action/timestamp instant]
                [:action/target target] [:action/requester requester] [:action/justification text]]))

(def ^{:stratum 2} valid-session?
  (m/validator [:map {:closed true} [:requester requester] [:mfa? :boolean] [:expires-at instant]]))

(def ^{:stratum 2} valid-access?
  (m/validator [:map {:closed true}
                [:requester requester] [:target target] [:policy/digest digest]
                [:rbac/role :keyword] [:rbac/permissions permissions] [:rbac/constraints constraints]
                [:approval/min-approvers nat-int?] [:approval/eligible [:set text]]
                [:approval/require-different-principal? :boolean] [:approval/timeout-ms pos-int?]]))

(comment (valid-action? nil))
