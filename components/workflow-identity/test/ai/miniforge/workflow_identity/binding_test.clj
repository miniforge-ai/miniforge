;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.binding-test
  (:require [ai.miniforge.workflow-identity.interface :as identity]
            [ai.miniforge.workflow-identity.seal-test :as vectors]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} v1-resume-record
  (let [controller {:issuer "test-controller" :custody (vectors/fixture-custody)}
        owner {:workflow/id (:workflow/id (vectors/fixture-claims))
               :workflow/identity-digest "db232b4b59649a7a7b22c3c8d8ebe23d64ee88b3ed58b69f669a5223f2e7d42f"
               :workflow/attempt-id #uuid "50000000-0000-4000-8000-000000000005"
               :authority/fence-generation 2}
        event (merge owner {:event/id #uuid "40000000-0000-4000-8000-000000000004"
                            :event/type :workflow/resumed :event/version "1.0.0"
                            :from-phase :implement :from-state :running :skipping [:plan]
                            :event/timestamp #inst "2026-12-12T00:00:01Z"
                            :event/sequence-number 17 :message "Workflow resumed at implement"})
        id (str (:event/id event))
        sealed (identity/bind-record controller owner :workflow/resumed id event)
        binding (:record/binding sealed)
        valid? (partial identity/record-valid? controller owner :workflow/resumed id)]
    (is (= "b4049aedabeed504f8c64158d2f5c7547d913c89f57ea786ff351faaab491ec2" (:binding/content-digest binding)))
    (is (= "8b975667e7b93eedca6f2e9e809ba10996bf7789ac25311a04dfa0ff323099b7" (:binding/signature binding)))
    (is (valid? sealed))
    (is (not (identity/record-valid? controller owner :workflow/started id sealed)))
    (is (not (identity/record-valid? controller owner :workflow/resumed "other" sealed)))
    (is (nil? (identity/bind-record controller owner :workflow/resumed id sealed)))
    (doseq [bad [(assoc sealed :message "changed") (assoc sealed :extra nil)
                 (assoc-in sealed [:record/binding :extra] true) (dissoc sealed :record/binding)]]
      (is (false? (valid? bad))))
    (doseq [bad [(update owner :authority/fence-generation inc)
                 (assoc owner :workflow/attempt-id (random-uuid))
                 (dissoc owner :workflow/attempt-id)
                 (dissoc owner :authority/fence-generation)]]
      (is (false? (identity/record-valid? controller bad :workflow/resumed id sealed)))
      (is (nil? (identity/bind-record controller bad :workflow/resumed id event))))))

(comment ::bindings)
