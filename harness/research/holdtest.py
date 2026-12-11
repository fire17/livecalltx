"""HOLD-guard self-test (no network, no cost): FakeRealtime + a temp HOLD file created mid-run.
Asserts: run exits 3, no session opens after HOLD appears (beyond the in-flight one), resume point logged,
and a pre-existing HOLD opens 0 sessions."""
from __future__ import annotations
import asyncio, json, os, sys, tempfile
from pathlib import Path
H = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(H))
from shieldlab.fakews import FakeRealtime, l0_scorer  # noqa: E402

async def main():
    hold = Path(tempfile.mkdtemp()) / "HOLD"
    tag = "_selftest_hold"
    out = H / "research/runs" / f"{tag}.jsonl"
    out.unlink(missing_ok=True)
    async with FakeRealtime(scorer=l0_scorer(), delay_s=0.05) as fake:
        env = {**os.environ, "SHIELD_RT_URL": fake.url, "SHIELD_HOLD_FILE": str(hold)}
        env.pop("SHIELD_RT_HOST", None)
        cmd = [sys.executable, str(H / "research/run.py"), "--config", str(H / "research/candidates/c00_baseline.json"),
               "--set", "dev", "--conc", "1", "--stub", "--tag", tag, "--ids-file", str(H / "research/dev57_benign_ids.txt")]
        p = await asyncio.create_subprocess_exec(*cmd, env=env, cwd=H, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
        while not out.exists() or len(out.read_text().splitlines()) < 3:
            await asyncio.sleep(0.05)
        hold.touch()
        n_at_hold = len(out.read_text().splitlines())
        txt = (await p.communicate())[0].decode()
        rows = len(out.read_text().splitlines())
        assert p.returncode == 3, (p.returncode, txt[-500:])
        assert "HELD" in txt, txt[-500:]
        assert rows <= n_at_hold + 1, (n_at_hold, rows)
        assert rows < 24, rows
        p2 = await asyncio.create_subprocess_exec(*cmd, env=env, cwd=H, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
        txt2 = (await p2.communicate())[0].decode()
        assert p2.returncode == 3 and "0 sessions opened" in txt2, txt2[-300:]
        assert len(out.read_text().splitlines()) == rows
        hold.unlink()
        p3 = await asyncio.create_subprocess_exec(*cmd, env=env, cwd=H, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
        txt3 = (await p3.communicate())[0].decode()
        assert p3.returncode == 0, txt3[-500:]
        assert len(out.read_text().splitlines()) == 24
    print(f"HOLDTEST PASS: held at {n_at_hold} rows -> stopped at {rows}; pre-held run opened 0; resume completed 24/24")

asyncio.run(main())
