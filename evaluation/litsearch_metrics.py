"""Aggregate fixed LitSearch rankings. All channels use the same ordered queries."""
import json
import math
from pathlib import Path
from statistics import mean


def summarize(rows, channel):
    hit5, hit10, recalls, reciprocal, ndcg = [], [], [], [], []
    for row in rows:
        relevant = set(row["refs"])
        ranks = [i for i, doc in enumerate(row[channel][:10], 1) if doc in relevant]
        hit5.append(bool(ranks and ranks[0] <= 5))
        hit10.append(bool(ranks))
        recalls.append(len(set(row[channel][:10]) & relevant) / len(relevant))
        reciprocal.append(1 / ranks[0] if ranks else 0)
        ideal = sum(1 / math.log2(i + 1) for i in range(1, min(10, len(relevant)) + 1))
        ndcg.append(sum(1 / math.log2(i + 1) for i in ranks) / ideal)
    return dict(hit5=mean(hit5), hit10=mean(hit10), recall10=mean(recalls),
                mrr10=mean(reciprocal), ndcg10=mean(ndcg)), hit10


def main():
    data = Path(__file__).with_name("litsearch_rankings.jsonl")
    rows = [json.loads(line) for line in data.read_text(encoding="utf-8").splitlines()]
    summaries, hits = {}, {}
    for channel in ("bm25", "dense", "hybrid"):
        summaries[channel], hits[channel] = summarize(rows, channel)
    comparisons = {}
    for baseline in ("bm25", "dense"):
        pairs = list(zip(hits[baseline], hits["hybrid"]))
        wins = pairs.count((False, True))
        losses = pairs.count((True, False))
        n = wins + losses
        p = min(1, 2 * sum(math.comb(n, k) for k in range(min(wins, losses) + 1)) / 2**n)
        comparisons[baseline] = dict(hybrid_wins=wins, hybrid_losses=losses, exact_mcnemar_p=p)
    print(json.dumps(dict(queries=len(rows), metrics=summaries, paired_hit10=comparisons), indent=2))


if __name__ == "__main__":
    main()
