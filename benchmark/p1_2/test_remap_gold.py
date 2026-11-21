# -*- coding: utf-8 -*-
import unittest

from remap_gold import coverage, map_gold_chunks


class RemapGoldTest(unittest.TestCase):
    def test_coverage_ignores_whitespace(self):
        self.assertEqual(coverage("甲 乙 丙", "甲 乙 丙"), 1.0)
        self.assertEqual(coverage("甲 乙 丙", "甲\n乙\n丙"), 1.0)

    def test_map_selects_all_overlapping_chunks(self):
        old = [{"chunkKey": "h_0", "source_name": "a.docx", "content": "第一段内容。第二段内容。"}]
        new = [
            {"chunkKey": "h_0", "source_name": "a.docx", "content": "第一段内容。"},
            {"chunkKey": "h_1", "source_name": "a.docx", "content": "第二段内容。"},
            {"chunkKey": "h_2", "source_name": "b.docx", "content": "第一段内容。第二段内容。"},
        ]
        mapped, detail = map_gold_chunks(old, new)
        self.assertIn("h_0", mapped)
        self.assertIn("h_1", mapped)
        self.assertNotIn("h_2", mapped)
        self.assertGreaterEqual(detail[0]["best_coverage"], 0.3)


if __name__ == "__main__":
    unittest.main()
