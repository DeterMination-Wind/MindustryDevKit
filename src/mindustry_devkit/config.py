"""Config loading helpers (JSON + HJSON-ish comments/trailing commas)."""
from __future__ import annotations

import json
import os
import re
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any


def _strip_jsonish(text: str) -> str:
    """Remove // and /* */ comments plus trailing commas outside JSON strings."""
    out: list[str] = []
    i = 0
    n = len(text)
    in_string = False
    escape = False
    while i < n:
        ch = text[i]
        if in_string:
            out.append(ch)
            if escape:
                escape = False
            elif ch == "\\":
                escape = True
            elif ch == '"':
                in_string = False
            i += 1
            continue
        if ch == '"':
            in_string = True
            out.append(ch)
            i += 1
        elif ch == "/" and i + 1 < n and text[i + 1] == "/":
            i += 2
            while i < n and text[i] not in "\r\n":
                i += 1
        elif ch == "/" and i + 1 < n and text[i + 1] == "*":
            i += 2
            while i + 1 < n and not (text[i] == "*" and text[i + 1] == "/"):
                i += 1
            i = min(n, i + 2)
        else:
            out.append(ch)
            i += 1
    no_comments = "".join(out)
    out = []
    i = 0
    n = len(no_comments)
    in_string = False
    escape = False
    while i < n:
        ch = no_comments[i]
        if in_string:
            out.append(ch)
            if escape:
                escape = False
            elif ch == "\\":
                escape = True
            elif ch == '"':
                in_string = False
            i += 1
            continue
        if ch == '"':
            in_string = True
            out.append(ch)
            i += 1
        elif ch == ",":
            j = i + 1
            while j < n and no_comments[j].isspace():
                j += 1
            if j < n and no_comments[j] in "}]":
                i += 1
            else:
                out.append(ch)
                i += 1
        else:
            out.append(ch)
            i += 1
    return "".join(out)


def load_jsonish(path: str | Path) -> Any:
    """Load JSON or a small HJSON subset (// comments, /* */ comments, trailing commas)."""
    text = Path(path).read_text(encoding="utf-8-sig")
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        return json.loads(_strip_jsonish(text))


def _expand(value: Any) -> str | None:
    """Expand ~ and environment variables; unresolved placeholders become None."""
    if value is None:
        return None
    s = os.path.expanduser(os.path.expandvars(str(value)))
    if re.search(r"\$\{?[A-Za-z_][A-Za-z0-9_]*\}?", s):
        return None
    return s


def _env_path(*names: str) -> Path | None:
    for name in names:
        value = os.environ.get(name)
        if value:
            return Path(os.path.expanduser(value))
    return None


@dataclass
class ProjectConfig:
    """Convenience view over a MindustryDevKit project.json file.

    Path fields support ``~`` and environment variables such as ``${MINDUSTRY_JAR}``,
    ``${JAVA_HOME}`` or ``${MLOG_CLI}``. Unknown keys are preserved in ``raw`` so projects can
    add their own sections without changing the scaffold.
    """

    name: str
    root: Path
    raw: dict[str, Any] = field(default_factory=dict)

    @classmethod
    def load(cls, path: str | Path) -> "ProjectConfig":
        p = Path(path).resolve()
        data = load_jsonish(p)
        root = p.parent
        return cls(name=str(data.get("name", root.name)), root=root, raw=data)

    def _resolve_value(self, value: Any) -> Path | None:
        expanded = _expand(value)
        if not expanded:
            return None
        q = Path(expanded)
        return q if q.is_absolute() else (self.root / q)

    def _path_value(self, key: str, default: str | None = None) -> Path | None:
        return self._resolve_value(self.raw.get(key, default))

    @property
    def game_jar(self) -> Path | None:
        return (self._path_value("gameJar") or self._path_value("game_jar")
                or _env_path("MINDUSTRY_JAR", "MINDUSTRY_GAME_JAR"))

    @property
    def java_home(self) -> str | None:
        return (_expand(self.raw.get("javaHome") or self.raw.get("java_home"))
                or os.environ.get("JAVA_HOME") or None)

    @property
    def mlog_cli(self) -> str | None:
        value = _expand(self.raw.get("mlogCli") or self.raw.get("mlog_cli")) or os.environ.get("MLOG_CLI")
        if not value:
            return None
        q = Path(value)
        return str(q if q.is_absolute() else (self.root / q))

    def path(self, key: str, default: str | None = None) -> Path | None:
        """Resolve a path from the top-level key or the nested ``paths`` object."""
        if key in self.raw:
            return self._resolve_value(self.raw.get(key))
        paths = self.raw.get("paths")
        if isinstance(paths, dict) and key in paths:
            return self._resolve_value(paths[key])
        return self._resolve_value(default)

    def section(self, key: str, default: Any = None) -> Any:
        return self.raw.get(key, default)
