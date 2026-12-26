#!/usr/bin/env python3
"""Makes android-api.txt again: update.py NEEDS TYPINGS. See README.md."""
import collections
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
WILD = "*"


def split(text):
    """The parts between commas that aren't inside brackets."""
    out, depth, part = [], 0, ""
    for c in text:
        if c in "<([{":
            depth += 1
        elif c in ">)]}":
            depth -= 1
        if c == "," and depth == 0:
            out.append(part)
            part = ""
        else:
            part += c
    return out + [part] if part.strip() else out


def typings(path):
    classes, names, stack, since = {}, {}, [], None
    for line in open(path, encoding="utf-8", errors="replace"):
        t = line.strip()
        m = re.search(r"@since (\d+)", t)
        if m:
            since = int(m[1])
        if t.startswith(("/*", "*", "//")):
            continue
        m = re.match(r'declare module "ns:native/android/([\w.]+)" \{', t)
        if m:
            stack, names, since = [m[1]], {}, None
            continue
        m = re.match(r'import \* as (\w+) from "ns:native/android/([\w.]+)"', t)
        if m:
            names[m[1]] = m[2]
            continue
        m = re.match(r"export (?:abstract )?(namespace|class|interface) ([\w$]+)(.*)\{$", t)
        if m:
            stack.append(m[2])
            if m[1] != "namespace":
                one = classes.setdefault(".".join(stack), {"since": since or 0, "members": collections.defaultdict(list), "parents": []})
                for parent in re.findall(r"(ns_\w+)((?:\.[\w$]+)+)", re.sub(r"<.*?>", "", m[3])):
                    one["parents"].append(names.get(parent[0], parent[0]) + parent[1])
            since = None
            continue
        if t.startswith("}"):
            if stack:
                stack.pop()
            since = None
            continue
        if t.endswith("{"):
            stack.append("?")
            continue
        owner = classes.get(".".join(stack))
        if owner is None or not t.endswith(";"):
            since = None
            continue

        def kind(ts):
            ts = re.sub(r"\s*\|\s*null", "", ts).strip()
            m = re.match(r'import\("ns:interop/android"\)\.JavaArray<(.*)>$', ts)
            if m:
                return "[" + kind(m[1])
            if ts in ("number", "boolean", "string", "void"):
                return ts
            m = re.match(r"(ns_\w+)((?:\.[\w$]+)+)", ts)
            return names.get(m[1], m[1]) + m[2] if m else WILD

        t = re.sub(r"^(?:(?:public|protected|static|abstract|readonly|final) )*", "", t[:-1])
        m = re.match(r"([\w$]+)(?:<.*?>)?\((.*)\)(?::\s*(.*))?$", t)
        if m:
            args = [kind(a.split(":", 1)[1]) if ":" in a else WILD for a in split(m[2])]
            owner["members"][m[1]].append((args, kind(m[3] or "void"), since or 0))
        else:
            m = re.match(r"([\w$]+)\??\s*(?::|=)\s*(.*)$", t)
            if m:
                owner["members"][m[1]].append((None, None, since or 0))
        since = None
    return classes


def shape(descriptor):
    """The types of a method as the typings write them. They have one word for all numbers and one for all texts."""
    out = []
    for array, one in re.findall(r"(\[*)([BSIJFDZCV]|L[^;]+;)", descriptor):
        if one in "BSIJFD":
            word = "number"
        elif one in ("C", "Ljava/lang/String;", "Ljava/lang/CharSequence;"):
            word = "string"
        elif one == "Z":
            word = "boolean"
        elif one == "V":
            word = "void"
        else:
            word = one[1:-1].replace("/", ".").replace("$", ".")
        out.append("[" * len(array) + word)
    return out[:-1], out[-1]


def fits(ts, wanted):
    if ts == wanted:
        return True
    # "Any" stands for an object, a type parameter, or an array of plain values.
    return ts.lstrip("[") == WILD and (wanted.count("[") >= ts.count("[")) and wanted != "void"


def main():
    needs, path = sys.argv[1:3]
    classes = typings(path)

    def look(owner, name, descriptor, seen):
        if owner in seen or owner not in classes:
            return []
        seen.add(owner)
        one = classes[owner]
        found = []
        for args, result, since in one["members"].get("constructor" if name == "<init>" else name, []):
            if (args is None) != (not descriptor.startswith("(")):
                continue
            if args is not None:
                wanted, back = shape(descriptor)
                if len(args) != len(wanted) or not all(map(fits, args, wanted)):
                    continue
                if name != "<init>" and not fits(result, back):
                    continue
            found.append(max(since, one["since"]))
        if name != "<init>":
            for parent in one["parents"] + ["java.lang.Object"]:
                found += [max(level, one["since"]) for level in look(parent, name, descriptor, seen)]
        return found

    reasons = []
    for line in open(os.path.join(HERE, "exceptions.txt")):
        if line.strip() and not line.startswith("#"):
            level, pattern, reason = line.rstrip("\n").split("\t")
            reasons.append((int(level), re.compile(pattern + r"\Z")))
    lines, unknown = [], []
    for need in open(needs).read().split("\n"):
        if not need:
            continue
        m = re.match(r"([^.]+)(?:\.([^(:]+):?(.*))?$", need)
        owners = [o.replace("/", ".").replace("$", ".") for o in m[1].split("|")]
        if m[2] is None:
            levels = [classes[o]["since"] for o in owners if o in classes]
        else:
            levels = [level for o in owners for level in look(o, m[2], m[3], set())]
        excepted = next((level for level, pattern in reasons if pattern.match(need)), None)
        if levels and min(levels) <= 26:
            lines.append(f"26 {need}")
        elif excepted is not None:
            lines.append(f"{excepted or max(min(levels, default=0), 27)} ! {need}")
        else:
            unknown.append((min(levels) if levels else None, need))
    with open(os.path.join(HERE, "android-api.txt"), "w") as out:
        out.write("# Made by update.py. What the APK needs of Android, and since which API. A mark says that exceptions.txt gives a reason.\n")
        out.write("\n".join(lines) + "\n")
    for level, need in unknown:
        print(f"{'missing' if level is None else 'since ' + str(level)}: {need}")
    print(f"{len(lines)} known, {len(unknown)} to look at", file=sys.stderr)


main()
