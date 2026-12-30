"""Read-only GitHub Actions client for the Hub experimental branch."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time
from zipfile import ZipFile

REPO = "niedigger4237/VladBox"
WORKFLOW = "final-integration.yml"


def client(gh):
    # Prefer an existing gh login. Git Credential Manager is optional and never interactive.
    env = dict(os.environ, GH_HOST="github.com", GH_PROMPT_DISABLED="1",
               GH_NO_UPDATE_NOTIFIER="1", GIT_TERMINAL_PROMPT="0", GCM_INTERACTIVE="never")
    for name in ("GH_DEBUG", "GIT_TRACE", "GIT_TRACE_CURL", "GCM_TRACE"):
        env.pop(name, None)
    if subprocess.run([gh, "auth", "status", "--hostname", "github.com"], env=env,
                      stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode:
        auth = subprocess.run(["git", "credential", "fill"], env=env, capture_output=True,
                              input=f"protocol=https\nhost=github.com\npath={REPO}.git\n\n".encode())
        fields = dict(line.split(b"=", 1) for line in auth.stdout.splitlines() if b"=" in line)
        if auth.returncode or fields.get(b"host") != b"github.com" or not fields.get(b"password"):
            raise ValueError("GitHub CLI requires an authorized github.com login")
        env["GH_TOKEN"] = fields[b"password"].decode()

    def api(path, output=None):
        # No URL, repository or ref is accepted from the artifact.
        command = [gh, "api", "--hostname", "github.com", f"repos/{REPO}/actions/{path}"]
        result = subprocess.run(command, env=env, stdout=output or subprocess.PIPE,
                                stderr=subprocess.DEVNULL, timeout=1200 if output else 60)
        if result.returncode:
            raise ValueError("GitHub Actions API failed. Check network and actions:read access.")
        if not output:
            return json.loads(result.stdout)
    return api


def source_revision(api, branch, lineage):
    for commit in lineage:
        if not re.fullmatch("[0-9a-f]{40}", commit):
            raise ValueError("Invalid source revision")
        runs = api(f"workflows/{WORKFLOW}/runs?event=push&head_sha={commit}")["workflow_runs"]
        if any(r["head_branch"] == branch and r.get("head_sha") == commit for r in runs):
            # Never substitute an older success for a failed or unfinished run.
            return commit
    raise ValueError("No Preview push with the same build inputs")


def trusted(run, branch, sha):
    return (run.get("event") == "push" and run.get("head_branch") == branch
            and run.get("head_sha") == sha and run.get("path") == ".github/workflows/" + WORKFLOW
            and (run.get("head_repository") or {}).get("full_name") == REPO
            and run.get("status") == "completed" and run.get("conclusion") == "success")


def artifact(api, run_id, name, suffix, dest, verify):
    items = api(f"runs/{int(run_id)}/artifacts?per_page=100")["artifacts"]
    item, = [a for a in items if a["name"] == name and not a["expired"]]
    dest.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=dest) as tmp:
        archive = Path(tmp) / "preview.zip"
        with archive.open("wb") as output:
            api(f"artifacts/{int(item['id'])}/zip", output)
        with archive.open("rb") as data:
            digest = hashlib.file_digest(data, "sha256").hexdigest()
        if item["digest"] != "sha256:" + digest or item["size_in_bytes"] != archive.stat().st_size:
            raise ValueError("Artifact digest or size mismatch")
        with ZipFile(archive) as package:
            apk, = [n for n in package.namelist() if n.endswith("-" + suffix + ".apk")]
            if not re.fullmatch(r"NieFigger-Hub-Preview-Build-[\w-]+\.apk", Path(apk).name):
                raise ValueError("Unexpected Preview filename")
            candidate = Path(tmp) / Path(apk).name
            with package.open(apk) as source, candidate.open("wb") as target:
                shutil.copyfileobj(source, target)
        verify(candidate)
        final = dest / candidate.name
        candidate.replace(final)
        print("GitHub artifact", item["id"], "SHA-256", digest)
        print(final)
        return final


def preview(gh, branch, sha, dest, verify):
    if not re.fullmatch("[0-9a-f]{40}", sha):
        raise ValueError("Expected full Hub commit")
    api = client(gh)
    for _ in range(150):
        runs = api(f"workflows/{WORKFLOW}/runs?event=push&head_sha={sha}&per_page=10")["workflow_runs"]
        run = next((r for r in runs if r["head_branch"] == branch), None)
        if run:
            print(f"https://github.com/{REPO}/actions/runs/{int(run['id'])}", run["status"], flush=True)
            if run["status"] == "completed":
                if not trusted(run, branch, sha):
                    raise ValueError("Untrusted or unsuccessful Preview run")
                return artifact(api, run["id"], "Hub-arm64-v8a", "arm64-v8a", dest / sha, verify)
        time.sleep(20)
    raise ValueError("No completed integration Preview for this commit within 50 minutes")
