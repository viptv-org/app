#!/usr/bin/env python3
import argparse
from pathlib import Path
import re
import sys

TEST_SOURCE_SETS = ("desktopTest", "commonTest")
ALL_TEST_SOURCE_SETS = ("desktopTest", "commonTest", "androidHostTest", "iosSimulatorArm64Test")


class Scanner:
    def __init__(self, text):
        self.text = text
        self.n = len(text)
        self.literals = []
        self.spans = []

    def skip_line_comment(self, i):
        j = self.text.find("\n", i)
        j = self.n if j < 0 else j
        self.spans.append((i, j))
        return j

    def skip_block_comment(self, i):
        j = self.text.find("*/", i + 2)
        j = self.n if j < 0 else j + 2
        self.spans.append((i, j))
        return j

    def skip_char(self, i):
        j = i + 1
        while j < self.n and self.text[j] != "'":
            if self.text[j] == "\\":
                j += 1
            j += 1
        j = min(j + 1, self.n)
        self.spans.append((i, j))
        return j

    def skip_string(self, i):
        raw = self.text.startswith('"""', i)
        j = i + 3 if raw else i + 1
        content_start = j
        while j < self.n:
            if raw and self.text.startswith('"""', j):
                end = j
                while end < self.n and self.text[end] == '"':
                    end += 1
                self.spans.append((i, end))
                self.literals.append((i, end, self.text[content_start : end - 3]))
                return end
            if not raw:
                if self.text[j] == "\\":
                    j += 2
                    continue
                if self.text[j] == '"':
                    self.spans.append((i, j + 1))
                    self.literals.append((i, j + 1, self.text[content_start:j]))
                    return j + 1
            if self.text[j] == "$" and j + 1 < self.n and self.text[j + 1] == "{":
                j = self.scan(j + 2, stop_brace=True)
                continue
            j += 1
        self.spans.append((i, self.n))
        self.literals.append((i, self.n, self.text[content_start : self.n]))
        return self.n

    def scan(self, i, stop_brace=False):
        depth = 0
        while i < self.n:
            if self.text.startswith("//", i):
                i = self.skip_line_comment(i)
            elif self.text.startswith("/*", i):
                i = self.skip_block_comment(i)
            elif self.text.startswith('"""', i):
                i = self.skip_string(i)
            elif self.text[i] == '"':
                i = self.skip_string(i)
            elif self.text[i] == "'":
                i = self.skip_char(i)
            elif stop_brace and self.text[i] == "{":
                depth += 1
                i += 1
            elif stop_brace and self.text[i] == "}":
                if depth == 0:
                    return i + 1
                depth -= 1
                i += 1
            else:
                i += 1
        return self.n


def scan(text):
    scanner = Scanner(text)
    scanner.scan(0)
    return scanner


def mask(text, keep_strings=False):
    result = list(text)
    for start, end in scan(text).spans:
        if keep_strings and text[start] in "\"'":
            continue
        for index in range(start, end):
            if result[index] != "\n":
                result[index] = " "
    return "".join(result)


def string_literals(text):
    for start, end, content in scan(text).literals:
        yield start, end, content


PATH_PATTERN = re.compile(r"^(?:src(?:/.*)?|\.\./.*)$")


def is_source_path(value):
    if not PATH_PATTERN.match(value):
        return False
    if "composeResources" in value or "/resources/" in value:
        return False
    return True


def source_evidence(text):
    evidence = []
    for start, end, value in string_literals(text):
        if is_source_path(value):
            evidence.append((start, end))
    return evidence


def matching(masked, start, open_char, close_char):
    depth = 0
    for index in range(start, len(masked)):
        if masked[index] == open_char:
            depth += 1
        elif masked[index] == close_char:
            depth -= 1
            if depth == 0:
                return index
    return len(masked) - 1


def expression_end(masked, start, decl_indent):
    depth = 0
    lines = masked[start:].split("\n")
    offset = start
    for line in lines:
        for char in line:
            if char in "([{":
                depth += 1
            elif char in ")]}":
                depth -= 1
        offset += len(line) + 1
        if depth > 0:
            continue
        rest = masked[offset:]
        if not rest.strip():
            return len(masked)
        next_line = rest.split("\n", 1)[0]
        indent = len(next_line) - len(next_line.lstrip())
        if next_line.strip() and indent <= decl_indent:
            return offset - 1
    return len(masked)


def declaration_scan(masked, start, decl_indent):
    depth = 0
    found = None
    offset = start
    lines = masked[start:].split("\n")
    for line in lines:
        for index, char in enumerate(line):
            if char in "([{":
                depth += 1
            elif char in ")]}":
                depth -= 1
            elif depth == 0 and found is None:
                if char == "=":
                    found = ("=", offset + index)
                elif line[index : index + 4] == " by ":
                    found = ("by", offset + index)
        offset += len(line) + 1
        if depth > 0:
            continue
        rest = masked[offset:]
        if not rest.strip():
            return offset - 1, found
        next_line = rest.split("\n", 1)[0]
        indent = len(next_line) - len(next_line.lstrip())
        if next_line.strip() and indent <= decl_indent:
            return offset - 1, found
    return len(masked), found


def declaration_end(masked, kind, after_params, decl_indent):
    if kind == "fun":
        index = after_params
        while index < len(masked) and masked[index] in " \t\r\n":
            index += 1
        if index < len(masked) and masked[index] == ":":
            depth = 0
            index += 1
            while index < len(masked):
                char = masked[index]
                if char == "(":
                    depth += 1
                elif char == ")":
                    depth -= 1
                elif depth == 0 and char in "{=":
                    break
                index += 1
        if index < len(masked) and masked[index] == "{":
            return matching(masked, index, "{", "}") + 1
        if index < len(masked) and masked[index] == "=":
            return expression_end(masked, index + 1, decl_indent)
        return index
    body_start = after_params
    end, found = declaration_scan(masked, body_start, decl_indent)
    if found is None:
        return end
    kind_of_body, position = found
    if kind_of_body == "=":
        return max(end, expression_end(masked, position + 1, decl_indent))
    brace = masked.find("{", position)
    if brace >= 0 and brace < end + 80:
        return max(end, matching(masked, brace, "{", "}") + 1)
    return end


def declarations(text, masked):
    nodes = []
    for match in re.finditer(r"\bfun\s+(?:(?:[\w<>?,][\w<>?, \t]*\.[ \t]*)?)(\w+)\s*\(", masked):
        name = match.group(1)
        line_start = masked.rfind("\n", 0, match.start()) + 1
        indent = len(masked[line_start:]) - len(masked[line_start:].lstrip())
        close = matching(masked, match.end() - 1, "(", ")")
        end = declaration_end(masked, "fun", close + 1, indent)
        nodes.append({"name": name, "start": match.start(), "end": end, "indent": indent})
    for match in re.finditer(r"\b(?:val|var)\s+(\w+)", masked):
        prefix = masked[masked.rfind("\n", 0, match.start()) + 1 : match.start()]
        if "(" in prefix or "," in prefix:
            continue
        name = match.group(1)
        line_start = masked.rfind("\n", 0, match.start()) + 1
        indent = len(masked[line_start:]) - len(masked[line_start:].lstrip())
        end = declaration_end(masked, "val", match.end(), indent)
        nodes.append({"name": name, "start": match.start(), "end": end, "indent": indent})
    nodes.sort(key=lambda node: node["start"])
    kept = []
    for node in nodes:
        if any(other["start"] <= node["start"] < other["end"] and other is not node for other in kept):
            continue
        kept.append(node)
    return kept


def test_positions(text, masked):
    positions = set()
    for match in re.finditer(r"@Test\b", masked):
        fun = re.search(r"\bfun\s+\w+\s*\(", masked[match.end() :])
        if fun:
            positions.add(match.end() + fun.start())
    return positions


def discover_file(path):
    text = path.read_text()
    evidence = source_evidence(text)
    if not evidence:
        return {}
    masked_code = mask(text, False)
    tests_at = test_positions(text, masked_code)
    nodes = declarations(text, masked_code)
    for node in nodes:
        node["test"] = node["start"] in tests_at
        body = masked_code[node["start"] : node["end"]]
        node["evidence"] = any(node["start"] <= start < node["end"] for start, _ in evidence)
        node["tokens"] = set(re.findall(r"\b[A-Za-z_]\w*\b", body))
    helpers = [node for node in nodes if not node["test"]]
    marked = {id(node) for node in helpers if node["evidence"]}
    changed = True
    while changed:
        changed = False
        for node in helpers:
            if id(node) in marked:
                continue
            if any(id(other) in marked and other["name"] in node["tokens"] for other in helpers if other is not node):
                marked.add(id(node))
                changed = True
    tests = [node for node in nodes if node["test"]]
    readers = [node for node in tests if node["evidence"] or any(id(helper) in marked and helper["name"] in node["tokens"] for helper in helpers)]
    if not readers:
        return {}
    return {node["name"]: node for node in readers}, [node["name"] for node in tests]


def test_class(path):
    text = path.read_text()
    package = re.search(r"^package\s+([\w.]+)", text, re.M)
    if not package:
        return None
    return f"{package.group(1)}.{path.stem}"


def discover(root, source_sets=TEST_SOURCE_SETS):
    filters = []
    for source_set in source_sets:
        directory = Path(root) / "composeApp" / "src" / source_set / "kotlin"
        if not directory.is_dir():
            continue
        for path in sorted(directory.rglob("*Test.kt")):
            found = discover_file(path)
            if not found:
                continue
            readers, tests = found
            fqcn = test_class(path)
            if not fqcn:
                continue
            if set(readers) == set(tests):
                filters.append(fqcn)
            else:
                for name in sorted(readers):
                    filters.append(f"{fqcn}.{name}")
    return filters


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--list", action="store_true")
    parser.add_argument("--root", default=str(Path(__file__).resolve().parent.parent))
    parser.add_argument("--all-sets", action="store_true")
    args = parser.parse_args()
    sets = ALL_TEST_SOURCE_SETS if args.all_sets else TEST_SOURCE_SETS
    filters = discover(args.root, sets)
    if args.list:
        print("\n".join(filters))
    else:
        print(f"{len(filters)} rule tests")
    return 0


if __name__ == "__main__":
    sys.exit(main())
