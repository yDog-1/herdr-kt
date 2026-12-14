from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from verify_release import check_inventory


class InventoryComparisonTest(unittest.TestCase):
    def test_missing_or_changed_case_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            generated = Path(directory) / 'generated.tsv'
            tracked = Path(directory) / 'tracked.tsv'
            generated.write_text('test_id\tdecision\nCore:one\tA\nCore:two\tB\n')
            tracked.write_bytes(generated.read_bytes())
            check_inventory(generated, tracked)
            for broken in ('test_id\tdecision\nCore:one\tA\n',
                           'test_id\tdecision\nCore:one\tA\nCore:two\tC\n'):
                tracked.write_text(broken)
                with self.assertRaisesRegex(ValueError, 'inventory differs'):
                    check_inventory(generated, tracked)


if __name__ == '__main__':
    unittest.main()
