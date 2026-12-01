"""Build the offline vanilla defaults table from pinned local mcmeta or vanilla report checkouts.

Pass a directory of <commit>/version.json and (<commit>/blocks/data.json or <commit>/reports/blocks.json),
then the output TSV. Optionally pass --base <existing.tsv> to merge new versions into an existing table.
The generated header identifies every source revision needed to reproduce the table.
"""
import argparse
import json
import re
from collections import defaultdict
from pathlib import Path

SOURCE_HEADER = "# Source: https://github.com/misode/mcmeta (summary/blocks) and official vanilla data reports (net.minecraft.data.Main --reports)."


def _validate_entry(block: str, domain: dict, defaults: dict) -> str:
    if not re.fullmatch(r"[a-z0-9_./-]+", block) or defaults.keys() != domain.keys():
        raise ValueError(f"Invalid block definition: {block}")
    for key, value in defaults.items():
        if not re.fullmatch(r"[a-z0-9_]+", key) or not re.fullmatch(r"[a-z0-9_-]+", value) or value not in domain[key]:
            raise ValueError(f"Invalid default for {block}.{key}")
    return ",".join(f"{key}={defaults[key]}" for key in sorted(defaults))


def _load_base_tsv(base_path: Path, facts: dict, sources: dict) -> None:
    for raw_line in base_path.read_text(encoding="utf-8").splitlines():
        if not raw_line.strip():
            continue
        if raw_line.startswith("#"):
            match = re.fullmatch(r"#\s*(\d+)\s+(\S+)\s+([0-9a-f]{40})\s*", raw_line)
            if match:
                version = int(match.group(1))
                if version in sources:
                    raise ValueError(f"Duplicate DataVersion in base TSV: {version}")
                sources[version] = (match.group(2), match.group(3))
            continue
        fields = raw_line.split("\t")
        if len(fields) != 3:
            raise ValueError(f"Invalid row column count in base TSV: {raw_line}")
        versions = [int(v) for v in fields[0].split(",")]
        signature = fields[1]
        for block in fields[2].split(","):
            facts[block, signature].extend(versions)


def _read_data_version(meta: dict, directory: Path) -> int:
    version = meta.get("data_version", meta.get("world_version"))
    if type(version) is not int or version < 0:
        raise ValueError(f"Invalid DataVersion in {directory / 'version.json'}")
    return version


def _load_mcmeta_blocks(report_path: Path) -> dict[str, str]:
    report = json.loads(report_path.read_text(encoding="utf-8"))
    if not report:
        raise ValueError(f"Empty block report: {report_path}")
    entries = {}
    for block, (domain, defaults) in report.items():
        entries[block] = _validate_entry(block, domain, defaults)
    return entries


def _load_vanilla_report_blocks(report_path: Path) -> dict[str, str]:
    report = json.loads(report_path.read_text(encoding="utf-8"))
    if not report:
        raise ValueError(f"Empty vanilla block report: {report_path}")
    entries = {}
    for raw_block, spec in report.items():
        if not raw_block.startswith("minecraft:"):
            raise ValueError(f"Unexpected non-minecraft block ID in vanilla report: {raw_block}")
        block = raw_block[len("minecraft:"):]
        domain = spec.get("properties", {})
        default_states = [s for s in spec.get("states", []) if s.get("default") is True]
        if len(default_states) != 1:
            raise ValueError(f"Expected exactly 1 default state for {raw_block}, found {len(default_states)}")
        defaults = default_states[0].get("properties", {})
        entries[block] = _validate_entry(block, domain, defaults)
    return entries


def build(checkouts: Path, base_tsv: Path | None = None) -> str:
    facts: dict[tuple[str, str], list[int]] = defaultdict(list)
    sources: dict[int, tuple[str, str]] = {}
    if base_tsv is not None:
        _load_base_tsv(base_tsv, facts, sources)

    for directory in sorted(checkouts.iterdir()):
        if not directory.is_dir():
            continue
        if not re.fullmatch(r"[0-9a-f]{40}", directory.name):
            raise ValueError(f"Expected a pinned 40-hex commit/digest directory: {directory}")
        meta = json.loads((directory / "version.json").read_text(encoding="utf-8"))
        version = _read_data_version(meta, directory)
        if version in sources:
            raise ValueError(f"Invalid or duplicate DataVersion {version} for {directory}")
        sources[version] = (meta["id"], directory.name)

        mcmeta_report = directory / "blocks" / "data.json"
        vanilla_report = directory / "reports" / "blocks.json"
        if mcmeta_report.is_file():
            entries = _load_mcmeta_blocks(mcmeta_report)
        elif vanilla_report.is_file():
            entries = _load_vanilla_report_blocks(vanilla_report)
        else:
            raise ValueError(f"Missing blocks/data.json or reports/blocks.json in {directory}")

        for block, signature in entries.items():
            facts[block, signature].append(version)

    if not sources:
        raise ValueError("No reports supplied")

    groups = defaultdict(list)
    for (block, signature), versions in facts.items():
        unique_versions = sorted(set(versions))
        if len(unique_versions) != len(versions):
            raise ValueError(f"Duplicate DataVersion detected for block {block}")
        groups[tuple(unique_versions), signature].append(block)

    lines = [SOURCE_HEADER]
    lines.extend(f"# {v} {name} {commit}" for v, (name, commit) in sorted(sources.items()))
    for (versions, signature), blocks in sorted(groups.items()):
        lines.append("\t".join([",".join(map(str, versions)), signature, ",".join(sorted(blocks))]))
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkouts", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--base", type=Path, default=None, help="Existing TSV to merge new versions into")
    args = parser.parse_args()
    data = build(args.checkouts, args.base)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(data.encode("utf-8"))
