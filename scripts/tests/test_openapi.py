"""Behavioral checks for private candidate handling; no Docker or business services."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("api01", Path(__file__).resolve().parents[1] / "openapi.py")
api = importlib.util.module_from_spec(spec)
spec.loader.exec_module(api)


def document():
    return {"openapi": "3.0.3", "paths": {"/api/v1/items/{id}": {"get": {"operationId": "get_stable", "responses": {"200": {"description": "ok"}}}}},
            "components": {"schemas": {"Item": {"type": "object"}}}}


class PrivateGenerationTests(unittest.TestCase):
    def test_canonicalization_preserves_all_values_and_array_order(self):
        value = {"z": ["second", "first"], "nullable": True, "example": "Ti\u1ebfng Vi\u1ec7t", "a": {"security": []}}
        self.assertEqual(value, json.loads(api.canonical(value)))
        self.assertEqual(api.canonical(value), api.canonical(dict(reversed(list(value.items())))))
        self.assertNotEqual(api.canonical(value), api.canonical(dict(value, z=["first", "second"])))

    def test_duplicate_json_members_fail_instead_of_silent_overwrite(self):
        with self.assertRaises(ValueError): json.loads('{"paths":{},"paths":{}}', object_pairs_hook=api.pairs_unique)

    def test_actual_31_header_is_rejected_without_rewrite(self):
        value = document(); value["openapi"] = "3.1.0"
        with self.assertRaises(ValueError): api.validate(value)
        self.assertEqual("3.1.0", value["openapi"])

    def test_missing_duplicate_operation_ids_and_empty_spec_fail(self):
        for kind in ("missing", "duplicate", "empty"):
            value = document()
            if kind == "missing": del value["paths"]["/api/v1/items/{id}"]["get"]["operationId"]
            if kind == "duplicate": value["paths"]["/api/v1/other"] = value["paths"]["/api/v1/items/{id}"]
            if kind == "empty": value["paths"] = {}
            with self.subTest(kind=kind), self.assertRaises(ValueError): api.validate(value)

    def test_internal_json_pointer_escape_is_resolved(self):
        value = document(); value["components"]["schemas"]["a/b~c"] = {"type": "string"}
        value["components"]["schemas"]["Item"] = {"$ref": "#/components/schemas/a~1b~0c"}
        self.assertEqual(1, api.validate(value)["references"])

    def test_unresolved_and_external_refs_fail(self):
        for ref in ("#/components/schemas/Missing", "https://example.invalid/spec.json#/Item"):
            value = document(); value["components"]["schemas"]["Item"] = {"$ref": ref}
            with self.subTest(ref=ref), self.assertRaises((ValueError, KeyError)): api.validate(value)

    def test_inventory_comparison_reports_missing_routes_and_schema_deltas(self):
        old, new = document(), document()
        new["paths"]["/api/v1/items/{id}"]["get"]["security"] = [{"BearerAuth": []}]
        inventory = {"mappings": [{"method": "GET", "path": "/api/v1/items/{itemId}", "classification": "primary-candidate-private"},
                                   {"method": "POST", "path": "/api/v1/missing", "classification": "primary-candidate-private"}]}
        result = api.differences(old, new, inventory)
        self.assertEqual(["POST /api/v1/missing"], result["runtimeMissingFromGenerated"])
        self.assertIn("security", result["changedOperations"]["GET /api/v1/items/{}"])

    def test_normalized_duplicate_routes_are_not_silently_collapsed(self):
        value = document(); value["paths"]["/api/v1/items/{other}"] = value["paths"]["/api/v1/items/{id}"]
        with self.assertRaises(ValueError): api.operations_by_route(value)

    def test_server_base_and_path_are_composed_before_route_comparison(self):
        manual = {"servers": [{"url": "http://localhost:8080/api/v1"}],
                  "paths": {"/items/{itemId}": {"get": {"responses": {}}}}}
        self.assertEqual({"GET /api/v1/items/{}"}, set(api.operations_by_route(manual)))
        manual["paths"]["/items/{itemId}"]["servers"] = [{"url": "/other"}]
        self.assertEqual({"GET /other/items/{}"}, set(api.operations_by_route(manual)))

    def test_inconsistent_server_paths_are_reported_as_ambiguous(self):
        value = document(); value["servers"] = [{"url": "/v1"}, {"url": "/v2"}]
        with self.assertRaises(ValueError): api.operations_by_route(value)

    def test_failed_repeat_invalidates_previous_comparison(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(api, "ROOT", Path(temp)), patch.object(api, "generation", side_effect=ValueError("synthetic")):
            path = Path(temp)/"build/openapi/comparison.json"; path.parent.mkdir(parents=True)
            path.write_text('{"status":"PASS","runIds":["stale"]}')
            with self.assertRaises(ValueError): api.generate(next(iter(api.launcher.APPROVED_IMAGES)))
            self.assertEqual({"status": "BLOCKED"}, api.load(path))

    def test_shared_run_identity_cannot_claim_independence(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(api, "ROOT", Path(temp)):
            run = (Path(temp)/"same", document(), "hash", {"runId": "same", "containerId": "same"}, "dependencies")
            with patch.object(api, "generation", return_value=run), self.assertRaises(ValueError):
                api.generate(next(iter(api.launcher.APPROVED_IMAGES)))
            self.assertEqual("BLOCKED", api.load(Path(temp)/"build/openapi/comparison.json")["status"])

    def test_semantic_change_fails_determinism(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(api, "ROOT", Path(temp)):
            changed = document(); changed["paths"]["/api/v1/items/{id}"]["get"]["responses"]["200"]["description"] = "changed"
            runs = [(Path(temp)/"one", document(), "hash", {"runId": "one", "containerId": "one"}, "dependencies"),
                    (Path(temp)/"two", changed, "hash", {"runId": "two", "containerId": "two"}, "dependencies")]
            with patch.object(api, "generation", side_effect=runs), self.assertRaises(ValueError): api.generate(next(iter(api.launcher.APPROVED_IMAGES)))


if __name__ == "__main__": unittest.main()
