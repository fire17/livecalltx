"""APIPlan per-clone client key for the srv2 realtime route (team-lead, 2026-12-11).

Read IN PLACE from /Users/magic/Creations/livecalltxb-lab/.apiplan-key (outside the repo), only when it is a regular,
owner-only (0600/0400) file; a present-but-unsafe file is refused. Never copied, printed, logged or passed as an
argument. Never create, unfreeze or revoke APIPlan keys from here.
"""
from __future__ import annotations

import os
import stat
from pathlib import Path

KEY_PATH = Path(__file__).resolve().parents[3] / ".apiplan-key"  # livecalltxb-lab/.apiplan-key


class KeyFileError(RuntimeError):
    pass


class Secret:
    """Holds the key; every textual form is redacted so it cannot leak through logs or tracebacks."""
    __slots__ = ("_v",)

    def __init__(self, v: str):
        self._v = v

    def reveal(self) -> str:
        return self._v

    def __repr__(self) -> str:
        return "Secret([redacted])"

    __str__ = __repr__

    def __format__(self, spec: str) -> str:
        return "[redacted]"

    def __reduce__(self):
        raise TypeError("Secret cannot be pickled")


def load_key(path: Path = KEY_PATH, required: bool = False) -> Secret | None:
    """None when absent (keyless is fine). Refuse a present file unless regular, ours, and mode 0600/0400."""
    try:
        st = os.lstat(path)
    except FileNotFoundError:
        if required:
            raise KeyFileError(f"key file missing: {path}") from None
        return None
    if stat.S_ISLNK(st.st_mode) or not stat.S_ISREG(st.st_mode):
        raise KeyFileError(f"key file must be a regular file, not a symlink: {path}")
    if st.st_uid != os.getuid():
        raise KeyFileError(f"key file not owned by the current user: {path}")
    mode = stat.S_IMODE(st.st_mode)
    if mode not in (0o600, 0o400):
        raise KeyFileError(f"key file mode is {mode:04o}; refusing (must be 0600): chmod 600 {path}")
    v = path.read_text(encoding="utf-8").strip()
    if not v or any(c.isspace() for c in v):
        raise KeyFileError(f"key file is empty or malformed: {path}")
    return Secret(v)


def auth_headers(key: Secret | None) -> dict:
    return {"Authorization": f"Bearer {key.reveal()}"} if key is not None else {}
