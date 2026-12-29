#!/usr/bin/env python3
"""List the cloud package's API from its Kotlin sources: what a host may call, and what is held back.

A declaration is on the host's list when it is public all the way out (no `private`, `internal` or `protected` on it or on a
class around it, not inside a function body or an initialiser) and neither it nor a class around it carries
`@SealedBucketInternal`. Overrides are left out: the declaration they override is listed where it is the package's own.
Standard library only, no network, nothing written but the page.

    python3 -I -B tools/package-api/package_api.py            # print the page
    python3 -I -B tools/package-api/package_api.py --write    # write docs/PACKAGE_API.md
    python3 -I -B tools/package-api/package_api.py --check    # exit 1 when docs/PACKAGE_API.md is not what the sources say

`--check` names the rows that differ. The package's own suite runs it (`PackageApiListTest` in `:cloudcore`), so a declaration a host
may call cannot appear, go or change shape without the page changing in the same commit.
"""

import argparse
import difflib
import re
import sys
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MODULES = ("cloudcore", "cloudcore-jdk")
MAIN = "src/main/kotlin"
PAGE = Path("docs/PACKAGE_API.md")
MARKER = "SealedBucketInternal"

HIDDEN = {"private", "internal", "protected"}
MODIFIERS = (
    r"public|private|internal|protected|open|abstract|final|sealed|data|enum|annotation|inner|value|inline|override|"
    r"suspend|const|lateinit|operator|infix|tailrec|external|companion|fun(?=\s+interface)"
)
ANNOTATION = r"@[\w.]+(?:\([^()]*\))?"
HEADER = re.compile(
    rf"^\s*((?:{ANNOTATION}\s+)*)((?:(?:{MODIFIERS})\s+)*)(class|interface|object|fun|val|var|typealias|constructor)\b(.*)$"
)
NAME = re.compile(r"\s*(\w+)")
# The primary constructor of a class header (`rest` starts after the keyword): its visibility, its annotations, and where its `(` is.
PRIMARY = re.compile(rf"\s*\w+\s*(?:<[^>]*>)?\s*((?:{ANNOTATION}\s+)*)(?:(private|internal|protected|public)\s+)?(?:constructor\s*)?\(")
FUN_NAME = re.compile(r"\s*(?:<[^>]*>\s*)?((?:[\w?]+(?:<[^>]*>)?\??\.)?`?\w+`?)")
PARAM = re.compile(rf"\s*((?:{ANNOTATION}\s+)*)((?:(?:private|internal|protected|public|override|open|final)\s+)*)(val|var)\s+(\w+)")
CONTINUES = (",", "(", ":", "=")


def blank(src):
    """[src] with comments and the insides of string and char literals replaced by spaces, line breaks kept, so the braces,
    brackets and annotations left are code. A string template is blanked with its string."""
    n = len(src)
    out = []

    def spaces(a, b):
        out.append("".join(c if c == "\n" else " " for c in src[a:b]))

    def string_end(i, raw):
        # From just past the opening quotes to just past the closing ones.
        while i < n:
            if raw and src.startswith('"""', i):
                j = i + 3
                while j < n and src[j] == '"':
                    j += 1
                return j
            c = src[i]
            if not raw and c == "\\":
                i += 2
            elif not raw and c in '"\n':
                return i + 1
            elif c == "$" and src.startswith("${", i):
                i = template_end(i + 2)
            else:
                i += 1
        return n

    def template_end(i):
        # From just past `${` to just past its `}`.
        depth = 1
        while i < n:
            if src.startswith('"""', i):
                i = string_end(i + 3, True)
                continue
            if src[i] == '"':
                i = string_end(i + 1, False)
                continue
            depth += {"{": 1, "}": -1}.get(src[i], 0)
            i += 1
            if depth == 0:
                return i
        return n

    i = 0
    while i < n:
        if src.startswith("//", i):
            j = src.find("\n", i)
            j = n if j < 0 else j
            spaces(i, j)
        elif src.startswith("/*", i):
            depth, j = 1, i + 2
            while j < n and depth:
                if src.startswith("/*", j):
                    depth, j = depth + 1, j + 2
                elif src.startswith("*/", j):
                    depth, j = depth - 1, j + 2
                else:
                    j += 1
            spaces(i, j)
        elif src.startswith('"""', i):
            j = string_end(i + 3, True)
            out.append('"""')
            spaces(i + 3, j - 3)
            out.append('"""')
        elif src[i] == '"':
            j = string_end(i + 1, False)
            out.append('"')
            spaces(i + 1, j - 1)
            out.append('"')
        elif src[i] == "'" and (m := re.match(r"'(?:\\.[^'\n]*|[^\\'\n])'", src[i : i + 10])):
            j = i + len(m.group(0))
            out.append("'" + " " * (j - i - 2) + "'")
        else:
            j = i + 1
            out.append(src[i])
        i = j
    return "".join(out)


def matching(code, at):
    """Index of the bracket that closes the one at [at], or the end of [code]."""
    pairs = {"(": ")", "[": "]", "{": "}"}
    depth = 0
    for k in range(at, len(code)):
        if code[k] in pairs:
            depth += 1
        elif code[k] in pairs.values():
            depth -= 1
            if depth == 0:
                return k
    return len(code)


def split_top(text):
    """The top-level comma-separated pieces of [text]."""
    pieces, depth, start = [], 0, 0
    for k, ch in enumerate(text):
        if ch in "([{":
            depth += 1
        elif ch in ")]}":
            depth -= 1
        elif ch == "," and depth == 0:
            pieces.append(text[start:k])
            start = k + 1
    pieces.append(text[start:])
    return pieces


def tidy(text):
    text = re.sub(r'"\s+"', '"..."', text)
    text = re.sub(r"\s+", " ", text).strip()
    text = re.sub(r"\(\s+", "(", text)
    text = re.sub(r",?\s+\)", ")", text)
    return text if len(text) <= 160 else text[:157] + "..."


def type_of(prop):
    """The declared type of a property header (`val name: Type`), or a note that it is inferred. Only the type: the page then never
    writes a name and a colon side by side, which the secret scanner reads as an assignment when the name is `secret`."""
    depth = 0
    for k, ch in enumerate(prop):
        depth += {"(": 1, "[": 1, "<": 1, ")": -1, "]": -1, ">": -1}.get(ch, 0)
        if ch == ":" and depth == 0:
            return tidy(re.sub(r"\s+get\(\)\s*$", "", prop[k + 1 :]))
    return "(inferred)"


def header_text(code, at):
    """The declaration from [at] to the end of its header (no body, no initialiser, no delegate), on one line."""
    depth, i = 0, at
    while i < len(code):
        c = code[i]
        if c in "([":
            depth += 1
        elif c in ")]":
            depth -= 1
        elif depth == 0 and (c in "{=" or code.startswith(" by ", i)):
            break
        elif depth == 0 and c == "\n":
            nxt = code[i + 1 :].lstrip(" ")
            if not code[at:i].rstrip().endswith(CONTINUES) and not nxt.startswith((":", ",", ".", "where ")):
                break
        i += 1
    return code[at:i]


@dataclass
class Decl:
    module: str
    file: str
    path: str
    kind: str
    signature: str
    marked: bool


@dataclass
class Scope:
    name: str = ""
    container: bool = True
    public: bool = True
    marked: bool = False
    is_class: bool = False


def parse(module, rel, src):
    """Every declaration of one file that is public all the way out (marked or not), in order."""
    code = blank(src)
    found = []
    stack = [Scope()]
    pending = None  # a class, object or interface whose body has not opened yet
    notes = ""  # annotations on lines of their own, for the declaration below them
    parens = 0
    at = 0
    prev = ""

    def owner():
        return [s.name for s in stack[1:] if s.name]

    def open_all_the_way():
        return all(s.public and s.container for s in stack)

    for line in code.split("\n"):
        stripped = line.strip()
        if pending is not None and parens == 0 and stripped and not prev.rstrip().endswith(CONTINUES) and not stripped.startswith((":", ",", "{", "where ", "by ")):
            pending = None
        if parens == 0 and stack[-1].container and stripped:
            m = HEADER.match(line)
            if re.fullmatch(rf"(?:{ANNOTATION}\s*)+", stripped):
                notes += " " + stripped
            elif m:
                annotations, mods, keyword, rest = notes + " " + m.group(1), m.group(2).split(), m.group(3), m.group(4)
                notes = ""
                start = at + m.start(3)
                shown = open_all_the_way() and not HIDDEN & set(mods) and "override" not in mods
                marked = MARKER in annotations or any(s.marked for s in stack)
                if keyword in ("class", "interface", "object"):
                    name = NAME.match(rest).group(1) if NAME.match(rest) else ""
                    if "companion" in mods and name in ("", "Companion"):
                        name = ""
                    kind = " ".join([w for w in mods if w in ("data", "enum", "sealed", "abstract", "open", "annotation", "value", "inner", "fun", "companion")] + [keyword])
                    head = header_text(code, start)
                    p = PRIMARY.match(rest) if keyword == "class" else None
                    if p:
                        ctor_at = at + m.start(4) + p.end() - 1
                        close = matching(code, ctor_at)
                        head = head.replace(code[ctor_at : close + 1], "(...)", 1)
                    if shown and name:
                        found.append(Decl(module, rel, ".".join(owner() + [name]), kind, tidy(head), marked))
                    scope = Scope(name, True, shown, marked, keyword == "class")
                    plain = keyword == "class" and not {"enum", "sealed", "abstract", "annotation"} & set(mods)
                    if p:
                        params = code[ctor_at + 1 : close]
                        if plain and shown and p.group(2) not in HIDDEN:
                            found.append(Decl(module, rel, ".".join(owner() + [name]) + "()", "constructor", tidy(name + "(" + params + ")"), marked or MARKER in p.group(1)))
                        for piece in split_top(params):
                            q = PARAM.match(piece)
                            if q and shown and not HIDDEN & set(q.group(2).split()) and "override" not in q.group(2):
                                prop = piece[q.start(3) :].split("=", 1)[0]
                                found.append(Decl(module, rel, ".".join(owner() + [name, q.group(4)]), q.group(3), type_of(prop), marked or MARKER in q.group(1)))
                    elif plain and shown:
                        found.append(Decl(module, rel, ".".join(owner() + [name]) + "()", "constructor", name + "()", marked))
                    pending = scope
                elif keyword == "constructor":
                    top = stack[-1]
                    if top.is_class and shown:
                        sig = re.sub(r"\)\s*:\s*(this|super)\b.*$", ")", tidy(top.name + header_text(code, start)[len("constructor") :]))
                        found.append(Decl(module, rel, ".".join(owner()) + "()", "constructor", sig, marked))
                elif shown:
                    nm = (NAME if keyword == "typealias" else FUN_NAME).match(rest)
                    if nm:
                        head = header_text(code, start)
                        sig = tidy(head) if keyword in ("fun", "typealias") else type_of(head)
                        found.append(Decl(module, rel, ".".join(owner() + [nm.group(1).strip("`")]), "const val" if "const" in mods else keyword, sig, marked))
            else:
                notes = ""
        for ch in line:
            if ch == "(":
                parens += 1
            elif ch == ")":
                parens = max(0, parens - 1)
            elif ch == "{":
                if pending is not None and parens == 0:
                    stack.append(pending)
                    pending = None
                else:
                    stack.append(Scope(container=False))
            elif ch == "}" and len(stack) > 1:
                stack.pop()
        prev = line
        at += len(line) + 1
    return found


def collect(root=ROOT):
    decls = []
    for module in MODULES:
        base = root / module / MAIN
        if not base.is_dir():
            raise SystemExit(f"package_api: no sources at {base}")
        for f in sorted(base.rglob("*.kt")):
            decls += parse(module, f.relative_to(base).as_posix(), f.read_text(encoding="utf-8"))
    return decls


def table(decls):
    rows = ["| file | declaration | kind | signature, or a property's type |", "|---|---|---|---|"]
    for d in decls:
        rows.append(f"| `{d.module}/{d.file}` | `{d.path}` | {d.kind} | `{d.signature.replace('|', '/')}` |")
    return rows


def page(decls):
    host = [d for d in decls if not d.marked]
    held = [d for d in decls if d.marked]
    per = ", ".join(f"{sum(d.module == m for d in host)} in `{m}`" for m in MODULES)
    out = [
        "# The cloud package's API, as its sources declare it",
        "",
        "Made by `python3 -I -B tools/package-api/package_api.py --write` from the main sources of `cloudcore/` and `cloudcore-jdk/`: do not",
        "edit it by hand (`--check` fails when it is out of date). It records what is public now, so that the host facade (split step 8) is",
        "designed from facts. It is not that design.",
        "",
        "- **What a host may call**: every declaration that is public all the way out and does not carry `@SealedBucketInternal`.",
        "- **Held back**: public declarations marked `@SealedBucketInternal`. They are public only so that the package's other module, its",
        "  tests and its fixtures can use them; a host app cannot opt in (`OptInGuardTest`).",
        "- Left out: `internal`, `private` and `protected` declarations, anything inside a function body, and overrides (the declaration they",
        "  override is listed where it is the package's). A constructor row is one a host can call; a property row of a class with a",
        "  constructor list is one of its `val`/`var` parameters, and a property row shows its type only. A string in a signature reads `\"...\"`.",
        "",
        f"{len(host)} declarations a host may call ({per}); {len(held)} held back.",
        "",
        "## What a host may call",
        "",
        *table(host),
        "",
        "## Held back (`@SealedBucketInternal`)",
        "",
        *table(held),
    ]
    return "\n".join(out) + "\n"


def changed(old, new, limit=40):
    """The rows [new] has and [old] lacks (`+`) and the other way round (`-`), at most [limit] of them: what a stale page says wrongly."""
    rows = [r for r in difflib.unified_diff(old.splitlines(), new.splitlines(), lineterm="", n=0) if r[:1] in "+-" and not r.startswith(("+++", "---"))]
    return rows[:limit] + ([f"... and {len(rows) - limit} more"] if len(rows) > limit else [])


def main(argv):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    mode = ap.add_mutually_exclusive_group()
    mode.add_argument("--write", action="store_true", help="write docs/PACKAGE_API.md")
    mode.add_argument("--check", action="store_true", help="exit 1 when docs/PACKAGE_API.md differs from the sources")
    args = ap.parse_args(argv)
    text = page(collect())
    target = ROOT / PAGE
    if args.write:
        target.write_text(text, encoding="utf-8")
        print(f"package_api: wrote {PAGE}")
    elif args.check:
        old = target.read_text(encoding="utf-8") if target.is_file() else ""
        if old != text:
            print(f"package_api: {PAGE} is out of date: run with --write", file=sys.stderr)
            for row in changed(old, text):
                print(row, file=sys.stderr)
            return 1
        print(f"package_api: {PAGE} is current")
    else:
        sys.stdout.write(text)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
