#!/usr/bin/env python3
import json, os, shutil, subprocess, sys, zipfile
from datetime import datetime
from pathlib import Path

def run_git(args, check=True, capture=True):
    res = subprocess.run(["git"] + args, stdout=subprocess.PIPE if capture else None, stderr=subprocess.PIPE if capture else None, text=True)
    if check and res.returncode != 0:
        raise RuntimeError(f"git {' '.join(args)} failed:\n{res.stderr or ''}")
    return (res.stdout or "").strip()

def git_blob_sha(path: Path) -> str:
    return "<MISSING>" if not path.exists() else run_git(["hash-object", str(path)])

def verify_protected(protected_map: dict, stage_label: str):
    mismatches = [(r, e, git_blob_sha(Path(r))) for r, e in protected_map.items() if git_blob_sha(Path(r)) != e]
    if mismatches:
        raise RuntimeError("[ABORT] Protected SHA mismatch " + stage_label + ": " + str(mismatches))
    print(f"[OK] Protected {len(protected_map)} files SHA verified ({stage_label}).")

def main():
    args = sys.argv[1:]
    if not args:
        sys.exit(2)
    zip_path = Path(args[0]).resolve()
    dry_run = "--dry-run" in args[1:]
    repo_root = Path(run_git(["rev-parse", "--show-toplevel"]))
    os.chdir(repo_root)
    with zipfile.ZipFile(zip_path, "r") as zf:
        manifest = json.loads(zf.read("drop_manifest.json").decode("utf-8"))
        target_branch = manifest["target_branch"]
        commit_message = manifest["commit_message"]
        protected = manifest["protected_blob_shas"]
        whitelist = manifest["payload_whitelist"]
        wl_set = set(whitelist)
        if not dry_run:
            run_git(["fetch", "origin", f"+refs/heads/{target_branch}:refs/remotes/origin/{target_branch}"])
            run_git(["checkout", "-B", target_branch, f"origin/{target_branch}"])
            run_git(["checkout", "--", "."])
            head_sha = run_git(["rev-parse", "HEAD"])
            (repo_root / ".git" / "krwifi_last_good_sha").write_text(head_sha + "\n", encoding="utf-8")
        verify_protected(protected, "PRE-EXTRACT")
        if dry_run:
            print(f"[DRY-RUN] {len(whitelist)} files ok")
            return
        for rel in whitelist:
            dst = repo_root / rel
            dst.parent.mkdir(parents=True, exist_ok=True)
            with zf.open(f"payload/{rel}") as sf, open(dst, "wb") as df:
                shutil.copyfileobj(sf, df)
        verify_protected(protected, "POST-EXTRACT")
        run_git(["add", "--"] + whitelist)
        staged = run_git(["diff", "--cached", "--name-only"]).splitlines()
        if staged:
            run_git(["commit", "-m", commit_message])
            run_git(["push", "origin", target_branch])
            print(f"[OK] Committed & pushed {len(staged)} files -> {run_git(['rev-parse','HEAD'])[:10]}")
        applied_dir = repo_root / ".git" / "krwifi_applied_drops"
        applied_dir.mkdir(parents=True, exist_ok=True)
        if str(zip_path).startswith(str(repo_root)):
            shutil.move(str(zip_path), str(applied_dir / f"{datetime.now().strftime('%Y%m%d_%H%M%S')}_{zip_path.name}"))
        print("[DONE] Phase 3A Feast applied cleanly.")

if __name__ == "__main__":
    main()
