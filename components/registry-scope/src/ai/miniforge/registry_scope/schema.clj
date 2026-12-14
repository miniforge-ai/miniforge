;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-scope.schema
  "The shapes a registry adapter takes and gives back."
  (:require
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Scope
  "The run a credential is for, and when it must stop working. The ids are
   UUIDs, so no id can hold a `/` or be the start of another."
  [:map {:closed true}
   [:scope/tenant-id :uuid]
   [:scope/run-id :uuid]
   [:scope/expires-at inst?]])

(def ^{:stratum 0} Credential
  "What a run authenticates to the registry with. `:credential/secret` is a
   secret; the id is not, and names the credential in records."
  [:map {:closed true}
   [:credential/id [:string {:min 1}]]
   [:credential/prefix [:string {:min 1}]]
   [:credential/username [:string {:min 1}]]
   [:credential/secret [:string {:min 1}]]
   [:credential/expires-at inst?]])

(defn ^{:stratum 0} run-prefix
  "The prefix of every repository `scope`'s run may use on `host`:
   `<host>/<tenant>/<run>/`."
  [host {:scope/keys [tenant-id run-id]}]
  (str host "/" tenant-id "/" run-id "/"))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} scope? (m/validator Scope))

(def ^{:stratum 1} credential? (m/validator Credential))

(comment
  (run-prefix "registry.test:5000" {:scope/tenant-id 1 :scope/run-id 2}))
