# -*- coding: utf-8 -*-
import math
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from metrics import mean, mrr_at, ndcg_at, precision_at, recall_at


class MetricsTest(unittest.TestCase):
    def test_recall_at_hits_gold_within_k(self):
        ranked = ["x", "g1", "y"]
        self.assertEqual(1.0, recall_at(ranked, {"g1"}, 3))
        self.assertEqual(0.0, recall_at(ranked, {"g1"}, 1))

    def test_precision_at_uses_fixed_k_denominator(self):
        ranked = ["g1", "x", "g2"]
        self.assertAlmostEqual(2 / 3, precision_at(ranked, {"g1", "g2"}, 3))

    def test_mrr_at_returns_reciprocal_rank_of_first_gold(self):
        self.assertAlmostEqual(0.5, mrr_at(["x", "g1", "g2"], {"g1", "g2"}, 5))
        self.assertEqual(0.0, mrr_at(["x", "y"], {"g1"}, 5))

    def test_ndcg_at_rewards_higher_rank(self):
        self.assertAlmostEqual(1.0, ndcg_at(["g1", "x"], {"g1"}, 2))
        self.assertAlmostEqual(1.0 / math.log2(3), ndcg_at(["x", "g1"], {"g1"}, 2))
        self.assertEqual(0.0, ndcg_at(["x", "y"], {"g1"}, 2))

    def test_ndcg_at_normalizes_by_ideal_dcg(self):
        self.assertAlmostEqual(1.0, ndcg_at(["g1", "g2"], {"g1", "g2"}, 5))
        self.assertAlmostEqual(1.0 / (1.0 + 1.0 / math.log2(3)),
                               ndcg_at(["g1", "x"], {"g1", "g2"}, 5))
        self.assertEqual(0.0, ndcg_at(["g1"], {"g1"}, 0))

    def test_mean_handles_empty(self):
        self.assertEqual(0.0, mean([]))
        self.assertAlmostEqual(0.5, mean([0.0, 1.0]))


if __name__ == "__main__":
    unittest.main()
