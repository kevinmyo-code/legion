"""Merge the unit-test shards' JUnit XML into one folder and prove the partition held (#540).

    python3 .github/scripts/merge_shards.py <shards-dir> <merged-dir> <expected-shard-count>

<shards-dir> holds one folder per shard (what download-artifact's `pattern:` makes). The split is by a
hash of the outer test class name, so a class lands in exactly one shard; this fails if any test class
has results in two shards, or if fewer shards than expected wrote XML. It copies every XML file into
<merged-dir>, prefixed with its shard so no two share a name. Totals are read afterwards from the merged
folder by junit_totals.py, never from a console.
"""

import glob
import os
import shutil
import sys
import xml.etree.ElementTree as ET


def main(shards_dir: str, merged_dir: str, expected: int) -> int:
    os.makedirs(merged_dir, exist_ok=True)
    owner: dict[str, str] = {}
    clash: set[str] = set()
    for path in sorted(glob.glob(os.path.join(shards_dir, "*", "*.xml"))):
        shard = os.path.basename(os.path.dirname(path))
        for case in ET.parse(path).getroot().iter("testcase"):
            cls = case.get("classname", "?")
            if owner.setdefault(cls, shard) != shard:
                clash.add(f"{cls}: {owner[cls]} and {shard}")
        shutil.copy(path, os.path.join(merged_dir, f"{shard}-{os.path.basename(path)}"))
    shards = sorted(set(owner.values()))
    print(f"{len(owner)} test classes across {len(shards)} shard(s): {', '.join(shards)}")
    if clash:
        print("test classes in more than one shard (the partition broke):\n  " + "\n  ".join(sorted(clash)))
        return 1
    if len(shards) != expected:
        print(f"expected results from {expected} shards, found {len(shards)}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2], int(sys.argv[3])))
