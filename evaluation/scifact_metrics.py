"""Score one claim against its cited abstract. Requires only Python 3.9+."""
import argparse
import csv
import json
import tarfile
from collections import Counter
from pathlib import Path

LABELS = ("SUPPORTED", "CONTRADICTED", "INSUFFICIENT")
GOLD = {"SUPPORT": "SUPPORTED", "CONTRADICT": "CONTRADICTED"}


def load_annotations(archive):
    by_id = {}
    with tarfile.open(archive) as data:
        for split in ("train", "dev"):
            for line in data.extractfile(f"data/claims_{split}.jsonl"):
                claim = json.loads(line)
                by_id[str(claim["id"])] = (split, claim["evidence"])
    return by_id


def annotated_label(annotations, claim_id, cited):
    split, documents = annotations[str(claim_id)]
    labels = {GOLD[item["label"]] for item in documents.get(str(cited), [])}
    if len(labels) > 1:
        raise ValueError(f"Ambiguous annotation for {claim_id}/{cited}")
    return split, next(iter(labels), "INSUFFICIENT")


def score(rows, threshold=0.55):
    counts = Counter()
    compared = correct_rule = correct_judge = 0
    seen = set()
    examples = []
    for row in rows:
        key = (row["id"], row["cited"])
        gold, prediction = row["gold"], row["verdict"]
        if key in seen or gold not in LABELS or prediction not in LABELS:
            raise ValueError(f"Invalid evaluation row {key}")
        seen.add(key)
        counts[gold, prediction] += 1
        if prediction != gold and len(examples) < 5:
            examples.append(dict(id=key[0], cited=key[1], gold=gold, prediction=prediction))
        if row["cited_rel"] not in (None, ""):
            rule = "SUPPORTED" if float(row["cited_rel"]) >= threshold else "INSUFFICIENT"
            compared += 1
            correct_rule += rule == gold
            correct_judge += prediction == gold
    matrix = {g: {p: counts[g, p] for p in LABELS} for g in LABELS}
    insufficient = sum(matrix["INSUFFICIENT"].values())
    return dict(samples=len(seen), confusion=matrix, accuracy=sum(counts[g, g] for g in LABELS) / len(seen),
                insufficient_false_support=counts["INSUFFICIENT", "SUPPORTED"] / insufficient if insufficient else None,
                comparable_samples=compared, threshold=threshold,
                rule_accuracy=correct_rule / compared if compared else None,
                judge_accuracy=correct_judge / compared if compared else None, error_examples=examples)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("predictions", nargs="?", type=Path, default=Path(__file__).with_name("scifact_predictions.csv"))
    parser.add_argument("--annotations", type=Path, help="Check labels against the original SciFact data.tar.gz")
    args = parser.parse_args()
    with args.predictions.open(encoding="utf-8", newline="") as source:
        rows = list(csv.DictReader(source))
    if args.annotations:
        labels = load_annotations(args.annotations)
        for row in rows:
            if annotated_label(labels, row["id"], row["cited"]) != (row["split"], row["gold"]):
                raise ValueError(f"Gold label mismatch: {row}")
    print(json.dumps(score(rows), indent=2))


if __name__ == "__main__":
    main()
