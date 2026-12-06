import tempfile
import unittest
from pathlib import Path

from cntrl.setup_models import existing_pair


class ExistingModelPairTests(unittest.TestCase):
    def test_missing_pair_is_not_reported_as_present(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.assertFalse(existing_pair(root / "model.xml", root / "model.bin"))

    def test_complete_pair_is_present(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            xml_path = root / "model.xml"
            bin_path = root / "model.bin"
            xml_path.write_text("<net/>", encoding="utf-8")
            bin_path.write_bytes(b"weights")
            self.assertTrue(existing_pair(xml_path, bin_path))

    def test_partial_pair_fails_explicitly(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            xml_path = root / "model.xml"
            xml_path.write_text("<net/>", encoding="utf-8")
            with self.assertRaisesRegex(RuntimeError, "Incomplete model asset pair"):
                existing_pair(xml_path, root / "model.bin")


if __name__ == "__main__":
    unittest.main()
