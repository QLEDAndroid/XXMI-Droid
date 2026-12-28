"""Static .ini outfit / toggle preset compiler for non-root Android XXMI mods."""
from __future__ import annotations

import argparse
import json
import re
from pathlib import Path
from typing import Any


def parse_ini_sections(text: str) -> list[tuple[str, list[str]]]:
    sections: list[tuple[str, list[str]]] = []
    cur: str | None = None
    lines: list[str] = []
    for raw in text.splitlines():
        s = raw.strip()
        if not s or s.startswith(";"):
            continue
        if s.startswith("[") and s.endswith("]"):
            if cur is not None:
                sections.append((cur, lines))
            cur = s[1:-1].strip()
            lines = []
        elif cur is not None:
            lines.append(s)
    if cur is not None:
        sections.append((cur, lines))
    return sections


def _humanize_key_section(sec_name: str) -> str:
    body = re.sub(r"^key[_\s\-]*", "", sec_name, flags=re.IGNORECASE)
    if not body:
        return "Toggle"
    # Split CamelCase and underscores/hyphens
    spaced = re.sub(r"([a-z0-9])([A-Z])", r"\1 \2", body)
    spaced = re.sub(r"[_\-]+", " ", spaced).strip()
    return spaced.title() if spaced else "Toggle"


def _parse_float_list(raw: str) -> list[float]:
    vals: list[float] = []
    for tok in raw.split(","):
        t = tok.strip()
        if not t:
            continue
        try:
            vals.append(float(t))
        except ValueError:
            continue
    return vals


def extract_presets_from_sections(
    sections: list[tuple[str, list[str]]],
    source_name: str = "",
) -> dict[str, Any]:
    constants: dict[str, float] = {}
    for sec, lines in sections:
        if sec.lower() != "constants":
            continue
        for line in lines:
            m = re.match(
                r"^(?:(?:global|persist)\s+)*(\$\w+)\s*=\s*([0-9.\-]+)",
                line,
                re.IGNORECASE,
            )
            if m:
                constants[m.group(1).lower()] = float(m.group(2))

    toggle_groups: list[dict[str, Any]] = []
    for sec, lines in sections:
        if not sec.lower().startswith("key"):
            continue
        key_bind = ""
        key_type = "cycle"
        var_cycles: list[tuple[str, list[float]]] = []

        for line in lines:
            if "=" not in line:
                continue
            lhs, rhs = [x.strip() for x in line.split("=", 1)]
            low_lhs = lhs.lower()
            if low_lhs == "key":
                key_bind = rhs
            elif low_lhs == "type":
                key_type = rhs.lower() or "cycle"
            elif lhs.startswith("$"):
                vals = _parse_float_list(rhs)
                if vals:
                    var_cycles.append((low_lhs, vals))

        if not var_cycles:
            continue

        group_label = _humanize_key_section(sec)
        for var_name, vals in var_cycles:
            default_val = constants.get(var_name, vals[0])
            is_binary = len(vals) == 2 and set(vals) == {0.0, 1.0}
            options: list[dict[str, Any]] = []
            for idx, v in enumerate(vals):
                if is_binary:
                    opt_label = "Off" if v == 0.0 else "On"
                else:
                    opt_label = f"{group_label} {idx + 1}"
                options.append({
                    "id": f"{var_name}:{v:g}",
                    "label": opt_label,
                    "value": v,
                    "is_default": v == default_val,
                })
            toggle_groups.append({
                "section": sec,
                "label": group_label,
                "key": key_bind,
                "type": key_type,
                "variable": var_name,
                "default_value": default_val,
                "options": options,
            })

    # Build flat selectable static preset list (Default + per-option overrides)
    presets: list[dict[str, Any]] = [
        {
            "id": "default",
            "label": "Default",
            "vars": dict(constants),
        }
    ]
    for grp in toggle_groups:
        var_name = grp["variable"]
        for opt in grp["options"]:
            if opt["is_default"]:
                continue
            merged_vars = dict(constants)
            merged_vars[var_name] = opt["value"]
            preset_id = f"{grp['section'].lower()}_{opt['value']:g}"
            preset_label = (
                f"{grp['label']}: {opt['label']}"
                if opt["label"] in ("On", "Off")
                else opt["label"]
            )
            presets.append({
                "id": preset_id,
                "label": preset_label,
                "vars": merged_vars,
            })

    return {
        "schema_version": 1,
        "source": source_name,
        "constants": constants,
        "toggle_groups": toggle_groups,
        "presets": presets,
    }


def compile_ini_presets(
    ini_path: Path,
    out_json_path: Path | None = None,
) -> dict[str, Any]:
    text = ini_path.read_text(encoding="utf-8", errors="replace")
    sections = parse_ini_sections(text)
    manifest = extract_presets_from_sections(sections, source_name=ini_path.name)
    if out_json_path is not None:
        out_json_path.parent.mkdir(parents=True, exist_ok=True)
        out_json_path.write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    return manifest


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description="Compile static [Key*]/[Constants] presets from an XXMI .ini.")
    p.add_argument("--ini", required=True, type=Path)
    p.add_argument("--out", required=True, type=Path)
    args = p.parse_args(argv)
    manifest = compile_ini_presets(args.ini, args.out)
    print(json.dumps(manifest, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
