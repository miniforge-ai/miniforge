;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.registry-http-test
  "Where a client finishes an upload, for each form of the address that a
   registry may give."
  (:require
   [ai.miniforge.hosting-target.registry-http :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} an-upload-ends-where-the-registry-said-test
  (doseq [[given location expected]
          [["a path" "/v2/app/blobs/uploads/1" "http://registry:5000/v2/app/blobs/uploads/1?digest=sha256:ab"]
           ["a path with a query" "/v2/app/blobs/uploads/1?_state=s%3D" "http://registry:5000/v2/app/blobs/uploads/1?_state=s%3D&digest=sha256:ab"]
           ["a whole address" "https://uploads.registry/1" "https://uploads.registry/1?digest=sha256:ab"]]]
    (testing (str "given " given " → the digest is added to it, and nothing in it changes")
      (is (= expected (sut/upload-uri "http://registry:5000/v2/app" location "sha256:ab"))))))
