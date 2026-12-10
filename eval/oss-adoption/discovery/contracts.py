# Copyright 2025-2026 Christopher Lester. SPDX-License-Identifier: Apache-2.0
"""Validate the small JSON Schema subset used at the model boundary."""
from __future__ import annotations


def validate(value: object, schema: dict) -> None:
    kind = schema["type"]
    expected = {"object": dict, "array": list, "string": str, "integer": int}[kind]
    if type(value) is not expected:
        raise ValueError(f"Expected model output type {kind}")
    if "enum" in schema and value not in schema["enum"]:
        raise ValueError("Unexpected model enum value")
    if kind == "object":
        if set(value) != set(schema["required"]):
            raise ValueError("Model object has unexpected or missing fields")
        for key, child in value.items():
            validate(child, schema["properties"][key])
    if kind == "array":
        if not schema.get("minItems", 0) <= len(value) <= schema.get("maxItems", 100):
            raise ValueError("Model array is outside its item budget")
        for child in value:
            validate(child, schema["items"])
