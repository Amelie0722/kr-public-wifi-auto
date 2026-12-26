#!/usr/bin/env python3
"""
KRWiFi Drop-Pack v1 — OS-agnostic pure-Python drop applier (Zero external dependencies).
Works identically on Linux, macOS, Git Bash, and Windows PowerShell.
Usage:
  python3 scripts/apply_drop.py krwifi_drop_phase2.zip [--dry-run]
"""
import json
import os
import shutil
import subprocess
import sys
import zipfile
from datetime import datetime
from pathlib import Path


def run_git(args, check=True, capture=True):
    res = subprocess.run(
        ["git"] + args,
        stdout=subprocess.PIPE if capture else None,
        stderr=subprocess.PIPE if capture else None,
        text=True,
    )
    if check and res.returncode != 0:
        raise RuntimeError(f"git {' '.join(args)} failed:\n{res.stderr or ''}")
    return (res.stdout or "").strip()


def git_blob_sha(path: Path) -> str:
    if not path.exists():
        return "<MISSING>"
    return run_git(["hash-object", str(path)])


def verify_protected(protected_map: dict, stage_label: str):
    mismatches = []
    for rel, expected in protected_map.items():
        actual = git_blob_sha(Path(rel))
        if actual != expected:
            mismatches.append((rel, expected, actual))
    if mismatches:
        lines = [f"[ABORT] Protected file SHA mismatch ({stage_label}):"]
        for rel, exp, act in mismatches:
            lines.append(f"  - {rel}\n      expected: {exp}\n      actual:   {act}")
        raise RuntimeError("\n".join(lines))
    print(f"[OK] Protected {len(protected_map)} files SHA verified ({stage_label}).")


def main():
    args = sys.argv[1:]
    if not args:
        print("Usage: python3 apply_drop.py <drop_pack.zip> [--dry-run]", file=sys.stderr)
        sys.exit(2)

    zip_path = Path(args[0]).resolve()
    dry_run = "--dry-run" in args[1:]
    if not zip_path.exists():
        raise FileNotFoundError(f"ZIP not found: {zip_path}")

    repo_root = Path(run_git(["rev-parse", "--show-toplevel"]))
    os.chdir(repo_root)
    print(f"[INFO] Repo root: {repo_root}")

    with zipfile.ZipFile(zip_path, "r") as zf:
        manifest = json.loads(zf.read("drop_manifest.json").decode("utf-8"))
        target_branch = manifest["target_branch"]
        commit_message = manifest["commit_message"]
        protected = manifest["protected_blob_shas"]
        whitelist = manifest["payload_whitelist"]

        # 1. Verify no unexpected paths in zip payload/
        payload_entries = [n for n in zf.namelist() if n.startswith("payload/") and not n.endswith("/")]
        wl_set = set(whitelist)
        for entry in payload_entries:
            rel = entry[len("payload/"):]
            if ".." in Path(rel).parts or rel.startswith("/") or rel not in wl_set:
                raise RuntimeError(f"[ABORT] Non-whitelisted or unsafe ZIP entry: {entry}")
        missing_in_zip = [w for w in whitelist if f"payload/{w}" not in payload_entries]
        if missing_in_zip:
            raise RuntimeError(f"[ABORT] Whitelist entries missing from ZIP: {missing_in_zip}")

        # 2. Check untracked leftover files in app/src/main/ that could cause Kotlin redeclaration
        porcelain = run_git(["status", "--porcelain"])
        untracked_kt = []
        for line in porcelain.splitlines():
            if line.startswith("?? "):
                p = line[3:].strip().strip('"')
                if p.startswith("app/src/main/") and p not in wl_set:
                    untracked_kt.append(p)
        if untracked_kt:
            print("[WARN] Untracked leftover files in app/src/main/ detected (moving to .git/krwifi_quarantine/):")
            qdir = repo_root / ".git" / "krwifi_quarantine" / datetime.now().strftime("%Y%m%d_%H%M%S")
            if not dry_run:
                qdir.mkdir(parents=True, exist_ok=True)
            for p in untracked_kt:
                print(f"  - quarantine: {p}")
                if not dry_run:
                    dst = qdir / p
                    dst.parent.mkdir(parents=True, exist_ok=True)
                    shutil.move(str(repo_root / p), str(dst))

        # 3. Align branch & record rollback marker
        if not dry_run:
            run_git(["fetch", "origin", f"+refs/heads/{target_branch}:refs/remotes/origin/{target_branch}"])
            run_git(["checkout", "-B", target_branch, f"origin/{target_branch}"])
            run_git(["checkout", "--", "."])
            head_sha = run_git(["rev-parse", "HEAD"])
            (repo_root / ".git" / "krwifi_last_good_sha").write_text(head_sha + "\n", encoding="utf-8")
            print(f"[OK] Aligned to {target_branch} @ {head_sha[:10]} (rollback marker saved).")
        else:
            print(f"[DRY-RUN] Current HEAD: {run_git(['rev-parse', 'HEAD'])[:10]} (branch align skipped).")

        # 4. Pre-extract protected SHA gate
        verify_protected(protected, "PRE-EXTRACT")

        # 5. Extract whitelisted payload
        if dry_run:
            print(f"[DRY-RUN] Would extract {len(whitelist)} whitelisted files:")
            for rel in whitelist:
                print(f"  + {rel}")
            print("[DRY-RUN] All checks PASSED.")
            return

        for rel in whitelist:
            dst = repo_root / rel
            dst.parent.mkdir(parents=True, exist_ok=True)
            with zf.open(f"payload/{rel}") as src_f, open(dst, "wb") as dst_f:
                shutil.copyfileobj(src_f, dst_f)
            if rel.endswith(".sh") or rel.endswith(".py"):
                try:
                    os.chmod(dst, 0o755)
                except OSError:
                    pass
        print(f"[OK] Extracted {len(whitelist)} whitelisted files.")

    # 6. Post-extract 2nd protected SHA gate
    verify_protected(protected, "POST-EXTRACT")

    # 7. Whitelist-only git add, commit, push
    run_git(["add", "--"] + whitelist)
    staged = run_git(["diff", "--cached", "--name-only"]).splitlines()
    for s in staged:
        if s not in wl_set:
            raise RuntimeError(f"[ABORT] Unexpected staged file outside whitelist: {s}")
    if not staged:
        print("[INFO] Nothing changed to commit.")
    else:
        run_git(["commit", "-m", commit_message])
        new_sha = run_git(["rev-parse", "HEAD"])
        print(f"[OK] Committed {len(staged)} files -> {new_sha[:10]}")
        run_git(["push", "origin", target_branch])
        print(f"[OK] Pushed origin/{target_branch}.")

    # 8. Quarantine applied ZIP cleanly outside working tree
    applied_dir = repo_root / ".git" / "krwifi_applied_drops"
    applied_dir.mkdir(parents=True, exist_ok=True)
    if zip_path.parent == repo_root or str(zip_path).startswith(str(repo_root)):
        dst_zip = applied_dir / f"{datetime.now().strftime('%Y%m%d_%H%M%S')}_{zip_path.name}"
        shutil.move(str(zip_path), str(dst_zip))
        print(f"[OK] Moved ZIP to {dst_zip}")

    print("[DONE] KRWiFi Drop-Pack v1 applied cleanly. Zero protected files touched.")


if __name__ == "__main__":
    main()
