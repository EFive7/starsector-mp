import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SKIP_DIRS = {"build", "dist", "runtime", ".git"}

def strip_java_strings(line):
    return re.sub(r'"(?:\\.|[^"\\])*"', '""', line)

def check_file(path):
    ext = os.path.splitext(path)[1].lower()
    issues = []
    with open(path, "r", encoding="utf-8", errors="replace") as f:
        lines = f.readlines()
    for idx, raw in enumerate(lines, 1):
        s = raw.strip()
        if not s:
            continue
        if ext == ".java":
            cleaned = strip_java_strings(raw)
            if "//" in cleaned or "/*" in cleaned or "*/" in cleaned:
                issues.append((idx, s[:80]))
        elif ext in (".py", ".ps1"):
            cleaned = strip_java_strings(raw)
            if cleaned.lstrip().startswith("#"):
                issues.append((idx, s[:80]))
        elif ext == ".bat":
            low = s.lower()
            if low.startswith("::") or low.startswith("rem ") or low == "rem":
                issues.append((idx, s[:80]))
    return issues

def main():
    total_files = 0
    total_issues = 0
    for dirpath, dirnames, filenames in os.walk(ROOT):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        for fn in filenames:
            ext = os.path.splitext(fn)[1].lower()
            if ext not in (".java", ".py", ".ps1", ".bat"):
                continue
            full = os.path.join(dirpath, fn)
            total_files += 1
            issues = check_file(full)
            if issues:
                total_issues += len(issues)
                print(f"COMMENT FOUND in {full}:")
                for ln, txt in issues:
                    print(f"  L{ln}: {txt}")
    print(f"Checked {total_files} code files -> {total_issues} comments found.")
    sys.exit(1 if total_issues > 0 else 0)

if __name__ == "__main__":
    main()
