# -*- coding: utf-8 -*-
import unittest

from compare import doc_keys, doc_metrics


class CompareTest(unittest.TestCase):
    def test_doc_keys_maps_hash_to_source(self):
        keys = ["abc_0", "abc_1", "def_0"]
        mapping = {"abc": "a.docx", "def": "b.docx"}
        self.assertEqual(doc_keys(keys, mapping), ["a.docx", "b.docx"])

    def test_doc_metrics_recall_precision_mrr(self):
        m = doc_metrics(["b.docx", "a.docx", "c.docx"], {"a.docx"}, 3)
        self.assertEqual(m["recall3"], 1.0)
        self.assertAlmostEqual(m["precision3"], 1 / 3)
        self.assertAlmostEqual(m["mrr5"], 0.5)


if __name__ == "__main__":
    unittest.main()
