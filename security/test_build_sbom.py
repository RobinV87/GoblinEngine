import unittest

from build_sbom import build


class InventoryTest(unittest.TestCase):
    def test_inventory_deduplicates_and_normalizes(self):
        module = {"group": "example.org", "name": "core", "version": "1.0"}
        python = {"installed": [
            {"metadata": {"name": "Example_Package", "version": "2.0"}},
            {"metadata": {"name": "pip", "version": "25.0"}},
        ]}
        result = build([module, module], python)
        self.assertEqual("CycloneDX", result["bomFormat"])
        self.assertEqual(
            ["pkg:maven/example.org/core@1.0", "pkg:pypi/example-package@2.0"],
            [row["purl"] for row in result["components"]],
        )

    def test_missing_inventory_fails(self):
        with self.assertRaises(ValueError):
            build([], {"installed": []})
        with self.assertRaises(ValueError):
            build([{"group": "g", "name": "n", "version": "1"}], {"installed": []})


if __name__ == "__main__":
    unittest.main()
