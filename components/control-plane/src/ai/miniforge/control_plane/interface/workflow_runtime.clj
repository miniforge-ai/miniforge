;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.interface.workflow-runtime
  "Class 1. Controller runtime checks under the current attempt's launch guard."
  (:require [ai.miniforge.control-plane.workflow-runtime :as runtime]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} select
  "Pass trusted host, live owner and optional preferred executor type. The host supplies
   :controller for admission, :current? for owner validation, ordered :executor-types,
   :policy? for owner, claims and runtime, and :available? for a permitted executor.
   Nil refuses acquisition. Keep a successful selection in protected controller state."
  runtime/select)

(def ^{:stratum 0} confirm!
  "Pass trusted host, live owner, retained selection and acquired provider receipt.
   :observe! checks owner and receipt against fresh provider identity and returns a
   canonical runtime class. :retain! durably records selection and acquisition evidence.
   Refusal requires containment. Recheck grants and authority separately before use."
  runtime/confirm!)

(comment ::trusted-host)
