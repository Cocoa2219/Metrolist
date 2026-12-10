#!/usr/bin/env python3
"""Generates the iOS String Catalog from the Android string resources.

Usage: generate_strings.py <android res dir> <output .xcstrings>
"""
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

FILES = ("strings.xml", "metrolist_strings.xml")
LOCALES = {"in": "id", "iw": "he", "zh-CN": "zh-Hans", "zh-TW": "zh-Hant"}


def locale_of(directory):
    """values -> en, values-pt-rBR -> pt-BR, values-b+sr+Latn -> sr-Latn; None for non-locale qualifiers."""
    if directory == "values":
        return "en"
    qualifier = directory[len("values-"):]
    if qualifier.startswith("b+"):
        return qualifier[2:].replace("+", "-")
    if not re.fullmatch(r"[a-z]{2,3}(-r[A-Z]{2})?", qualifier):
        return None
    tag = qualifier.replace("-r", "-")
    return LOCALES.get(tag, tag)


def convert(element):
    text = "".join(element.itertext()).strip()
    if len(text) >= 2 and text[0] == text[-1] == '"':
        text = text[1:-1]
    else:
        text = re.sub(r"\s+", " ", text)
    text = re.sub(r"\\(.)", lambda m: {"n": "\n", "t": "\t"}.get(m.group(1), m.group(1)), text)
    return re.sub(r"%(\d+\$)?s", lambda m: f"%{m.group(1) or ''}@", text)


def unit(value):
    return {"stringUnit": {"state": "translated", "value": value}}


def build(res):
    strings = {}
    for directory in sorted(p for p in res.iterdir() if p.name.startswith("values")):
        locale = locale_of(directory.name)
        if locale is None:
            continue
        for name in FILES:
            path = directory / name
            if not path.exists():
                continue
            for element in ET.parse(path).getroot():
                key = element.get("name")
                if element.tag == "string":
                    localization = unit(convert(element))
                elif element.tag == "plurals":
                    forms = {item.get("quantity"): unit(convert(item)) for item in element}
                    if "other" not in forms:
                        continue
                    localization = {"variations": {"plural": forms}}
                else:
                    continue
                strings.setdefault(key, {"localizations": {}})["localizations"][locale] = localization
    # Keys that only exist in a translation are stale on Android too.
    strings = {k: v for k, v in strings.items() if "en" in v["localizations"]}
    return {"sourceLanguage": "en", "strings": dict(sorted(strings.items())), "version": "1.0"}


def self_check():
    assert locale_of("values") == "en"
    assert locale_of("values-pt-rBR") == "pt-BR"
    assert locale_of("values-zh-rCN") == "zh-Hans"
    assert locale_of("values-b+sr+Latn") == "sr-Latn"
    assert locale_of("values-night-v31") is None and locale_of("values-v31") is None
    sample = ET.fromstring(r'<string name="x">Don\'t   play\n%1$s (%d of %s)</string>')
    assert convert(sample) == "Don't play\n%1$@ (%d of %@)", convert(sample)
    quoted = ET.fromstring('<string name="x">"  kept "</string>')
    assert convert(quoted) == "  kept "


if __name__ == "__main__":
    self_check()
    catalog = build(Path(sys.argv[1]))
    Path(sys.argv[2]).write_text(json.dumps(catalog, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"{len(catalog['strings'])} keys written to {sys.argv[2]}")
