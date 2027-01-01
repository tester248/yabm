#!/usr/bin/env python3
"""
One-time Modrinth project creation for YABM.

Creates the Modrinth project (slug: yabm) with the listing body from
MODRINTH.md and the icon from src/main/resources/assets/yabm/icon.png.

Usage:
    MODRINTH_TOKEN=<pat with PROJECT_CREATE scope> python3 scripts/modrinth_create.py

The token is read from the environment only; it is never written to disk.
After creation, put the printed project ID into gradle.properties as
modrinth_project_id and publish with:
    MODRINTH_TOKEN=<pat with VERSION_CREATE scope> ./gradlew modrinth
"""
import json
import os
import sys
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parent.parent
API = "https://api.modrinth.com/v2"

token = os.environ.get("MODRINTH_TOKEN", "").strip()
if not token:
    sys.exit("MODRINTH_TOKEN is required (create one at https://modrinth.com/settings/pats)")

body = (ROOT / "MODRINTH.md").read_text(encoding="utf-8")
icon_path = ROOT / "src/main/resources/assets/yabm/icon.png"
if not icon_path.is_file():
    sys.exit(f"icon not found: {icon_path}")

data = {
    "slug": "yabm",
    "title": "YABM",
    "description": (
        "Whole-server ZIP backups to OneDrive — plain archives, keep-N rotation, "
        "player-gated schedule, restore with any unzip tool."
    ),
    "categories": ["utility", "management"],
    "project_type": "mod",
    "client_side": "unsupported",
    "server_side": "required",
    "body": body,
    "license_id": "Apache-2.0",
    "source_url": "https://github.com/tester248/yabm",
    "issues_url": "https://github.com/tester248/yabm/issues",
    "wiki_url": "https://github.com/tester248/yabm#readme",
    "initial_versions": [],
}

headers = {"Authorization": f"Bearer {token}", "User-Agent": "tester248/yabm (release script)"}

# Fail early with a clear message if the slug is taken.
check = requests.get(f"{API}/project/yabm", headers=headers, timeout=30)
if check.status_code == 200:
    existing = check.json()
    print(f"Project already exists: id={existing['id']} slug={existing['slug']}")
    print("Set modrinth_project_id to that ID and run ./gradlew modrinth")
    sys.exit(0)

with icon_path.open("rb") as icon:
    files = {
        "data": (None, json.dumps(data), "application/json"),
        "icon": ("icon.png", icon, "image/png"),
    }
    res = requests.post(f"{API}/project", headers=headers, files=files, timeout=60)

if res.status_code not in (200, 201):
    sys.exit(f"Project creation failed: HTTP {res.status_code}\n{res.text[:1500]}")

project = res.json()
print("Modrinth project created:")
print(f"  id:   {project['id']}")
print(f"  slug: {project['slug']}")
print(f"  url:  https://modrinth.com/mod/{project['slug']}")
print()
print("Next:")
print(f"  echo 'modrinth_project_id={project['id']}' >> gradle.properties")
print("  MODRINTH_TOKEN=<token> ./gradlew modrinth")
