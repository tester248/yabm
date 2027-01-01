#!/usr/bin/env python3
"""
Submit the YABM draft project on Modrinth for moderator review.

New projects are created as drafts (see scripts/modrinth_create.py) and must
have at least one version before they can be submitted. This script PATCHes
the project to status "processing" with requested_status "approved", which
puts it in Modrinth's review queue. Once approved it becomes public.

Usage:
    MODRINTH_TOKEN=<pat with PROJECT_WRITE scope> python3 scripts/modrinth_submit.py [PROJECT_ID]

PROJECT_ID defaults to the value of modrinth_project_id in gradle.properties.
The token is read from the environment only; it is never written to disk.
"""
import os
import re
import sys
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parent.parent
API = "https://api.modrinth.com/v2"

token = os.environ.get("MODRINTH_TOKEN", "").strip()
if not token:
    sys.exit("MODRINTH_TOKEN is required (create one at https://modrinth.com/settings/pats)")

project_id = sys.argv[1].strip() if len(sys.argv) > 1 else ""
if not project_id:
    props = (ROOT / "gradle.properties").read_text(encoding="utf-8")
    match = re.search(r"^modrinth_project_id\s*=\s*(\S+)\s*$", props, re.MULTILINE)
    project_id = match.group(1) if match else ""
if not project_id:
    sys.exit("No project ID given and modrinth_project_id is empty in gradle.properties")

headers = {"Authorization": f"Bearer {token}", "User-Agent": "tester248/yabm (release script)"}

project = requests.get(f"{API}/project/{project_id}", headers=headers, timeout=30)
if project.status_code != 200:
    sys.exit(f"Could not fetch project {project_id}: HTTP {project.status_code}\n{project.text[:1000]}")
info = project.json()
if not info.get("versions"):
    sys.exit("Project has no versions yet; upload the first version with ./gradlew modrinth before submitting.")

res = requests.patch(
    f"{API}/project/{project_id}",
    headers=headers,
    json={"status": "processing", "requested_status": "approved"},
    timeout=30,
)
if res.status_code not in (200, 204):
    sys.exit(f"Submit failed: HTTP {res.status_code}\n{res.text[:1500]}")

after = requests.get(f"{API}/project/{project_id}", headers=headers, timeout=30).json()
print(f"Submitted project {after.get('slug', project_id)} for review; status={after.get('status')}")
print("It becomes public once Modrinth moderators approve it.")
