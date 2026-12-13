#!/usr/bin/env python3
"""Inventory science citations across all Git-tracked UTF-8 text. No app packaging.
Identifiers are extracted, not resolved; author/year matches are review candidates.
No full source lines or arbitrary URLs are copied into the report.
"""
import argparse
import collections
import json
import pathlib
import re
import subprocess

PATTERNS = {
    "DOI": r"(?i)\b10\.\d{4,9}/[-._;()/:A-Z0-9]+",
    "PMID": r"(?i)\b(?:PMID\s*[:=]?\s*|pubmed\.ncbi\.nlm\.nih\.gov/)(\d{5,10})\b",
    "PMCID": r"(?i)\bPMC\d{5,10}\b",
    "arXiv": r"(?i)\barXiv\s*[:/]\s*(?:\d{4}\.\d{4,5}|[a-z.-]+/\d{7})(?:v\d+)?",
    "PhysioNet": r"(?i)physionet\.org/(?:content|files)/[a-z0-9_-]+(?:/[0-9.]+)?",
    "author-year candidate": r"\b[A-Z][A-Za-z'’-]+(?:\s+et al\.|\s+and\s+[A-Z][A-Za-z'’-]+|\s*/\s*[A-Z][A-Za-z'’-]+)?\s*\(?\s*(?:19[0-9]{2}|20[0-9]{2})\b",
}
def main():
    p = argparse.ArgumentParser()
    p.add_argument("--output", type=pathlib.Path, default=pathlib.Path("science-reference-audit"))
    args = p.parse_args()
    root = pathlib.Path(subprocess.check_output(["git","rev-parse","--show-toplevel"],text=True).strip())
    paths = subprocess.check_output(["git","ls-files","-z"],cwd=root).decode().split("\0")
    tracked = sorted(set(x for x in paths if x))
    hits = collections.defaultdict(list)
    scanned, skipped, nohits = [], [], []
    for name in tracked:
        file = root/name
        if not file.is_file() or file.is_symlink():
            skipped.append({"path":name,"reason":"missing or nonregular"})
            continue
        try:
            data = file.read_bytes()
            if b"\0" in data:
                raise ValueError("binary")
            content = data.decode("utf-8")
        except (UnicodeError, ValueError, OSError):
            skipped.append({"path":name,"reason":"binary, unreadable or non-UTF-8"})
            continue
        scanned.append(name)
        found = False
        for lineno,line in enumerate(content.splitlines(),1):
            for kind,regex in PATTERNS.items():
                for match in re.finditer(regex,line):
                    value = (match.group(1) if kind=="PMID" else match.group(0)).strip().rstrip(".,;")
                    if kind=="DOI":
                        while value.endswith(")") and value.count(")")>value.count("("):
                            value=value[:-1]
                    if len(value)>200:
                        continue
                    key = (kind,value.casefold())
                    hits[key].append({"path":name,"line":lineno,"value":value})
                    found = True
        if not found:
            nohits.append(name)
    output = args.output
    output.mkdir(parents=True,exist_ok=True)
    report = {
        "commit":subprocess.check_output(["git","rev-parse","HEAD"],cwd=root,text=True).strip(),
        "tracked_files":len(tracked),"scanned_text_files":len(scanned),
        "skipped":skipped,"files_without_matching_citations":nohits,
        "references":[{"kind":k[0],"identifier":v[0]["value"],"locations":v}
                      for k,v in sorted(hits.items())],
        "limitations":"Lexical inventory, not scientific verification. Author/year matches may be false positives; unrecognised citations and sources absent from code need manual review. A match does not establish algorithm validity."
    }
    (output/"references.json").write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding="utf-8")
    lines=["# ALKE scientific citation inventory","",
           "Commit: "+report["commit"],
           f"Git-tracked entries: {len(tracked)}; UTF-8 text scanned: {len(scanned)}; skipped: {len(skipped)}.",
           "",report["limitations"],""]
    for ref in report["references"]:
        kind,value=ref["kind"],ref["identifier"]
        url={"DOI":"https://doi.org/","PMID":"https://pubmed.ncbi.nlm.nih.gov/","PMCID":"https://pmc.ncbi.nlm.nih.gov/articles/","PhysioNet":"https://"}.get(kind)
        title=f"[{value}]({url}{value})" if url else value
        lines.append(f"## {kind}: {title}")
        lines.extend(f"- \`{loc['path']}:{loc['line']}\`" for loc in ref["locations"])
        lines.append("")
    lines += ["## Files without lexical matches",""]+["- \`"+name+"\`" for name in nohits]+["","## Skipped entries",""]+["- \`"+row["path"]+"\`: "+row["reason"] for row in skipped]
    (output/"REFERENCES.md").write_text("\n".join(lines)+"\n",encoding="utf-8")
    print(f"Scanned {len(scanned)} text files; {len(hits)} distinct citation strings; {len(skipped)} skipped.")
if __name__=="__main__":
    main()
