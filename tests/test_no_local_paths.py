"""Guard against re-introducing machine-specific paths or old project naming."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SELF = Path(__file__).resolve()

FORBIDDEN = [
    "\u534e\u7855",            # local Windows user name
    "MlogCli_alt_precision",
    "MlogCli-0.1.0",
    "D:\\exe",
    "D:/exe",
    "C:\\Users\\",
    "C:/Users/",
    "jdk-25",
    "MindustryAI",
    "mindustry_ai",
    "mindustry-ai",
    "MINDUSTRY_AI",
    "mindustryai",
]

TEXT_SUFFIXES = {".py", ".java", ".ps1", ".md", ".json", ".toml", ".txt", ".yml", ".yaml", ".cfg", ".ini"}
TEXT_NAMES = {"README", "LICENSE", ".gitignore"}
SKIP_DIRS = {".git", "__pycache__", ".venv", "venv", "build", "dist"}


class TestNoLocalPaths(unittest.TestCase):
    def test_scaffold_has_no_machine_specific_paths(self):
        hits = []
        for f in sorted(ROOT.rglob("*")):
            if not f.is_file() or f.resolve() == SELF:
                continue
            rel_parts = f.relative_to(ROOT).parts
            if any(part in SKIP_DIRS for part in rel_parts[:-1]):
                continue
            if rel_parts[:2] == ("java", "build"):
                continue
            if f.suffix.lower() not in TEXT_SUFFIXES and f.name not in TEXT_NAMES:
                continue
            text = f.read_text(encoding="utf-8", errors="replace")
            for needle in FORBIDDEN:
                if needle in text:
                    hits.append(f"{f.relative_to(ROOT)}: {needle!r}")
        self.assertEqual(hits, [], "machine-specific or old-name references found:\n" + "\n".join(hits))


if __name__ == "__main__":
    unittest.main()
