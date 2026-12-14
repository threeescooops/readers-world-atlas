"""Use the installed atlas's exact map, sheet, aliases, snapshot and dragon."""
import json
from pathlib import Path
import re
import shutil
import sys
import unicodedata

repo, out = (Path(s) for s in sys.argv[1:])
atlas = (repo / "atlas.html").read_text()
assets, resources = out / "assets", out / "res"
assets.mkdir(parents=True, exist_ok=True)
shutil.copytree(repo / "android/res", resources, dirs_exist_ok=True)
(resources / "drawable-nodpi").mkdir(exist_ok=True)
shutil.copyfile(repo / "icons/dragon-192.png", resources / "drawable-nodpi/dragon.png")
# A native app has its own installation and launch controls.
page = re.sub(r'<script>\s*\(\(\) => \{\s*const installButton =.*?</script>', '', atlas, flags=re.S)
(assets / "atlas.html").write_text(page)
for filename in ("ledger-core.js", "ledger-ui.js", "ledger-ui.css", "sheet-config.json"):
    shutil.copyfile(repo / filename, assets / filename)
sheet = re.search(r"const SHEET='([^']+)'", atlas)[1]
alias = json.loads(re.search(r"^const ALIAS=(.*);$", atlas, re.M)[1].replace("'", '"'))
books = json.loads(re.search(r'^const SNAPSHOT=(.*);$', atlas, re.M)[1])
def key(v):
    v = re.sub('[\u0300-\u036f]', '', unicodedata.normalize('NFD', v)).lower().replace('&',' and ')
    v = re.sub('[^a-z0-9]+', ' ', v).strip()
    return alias.get(v, v)
countries = {key(r["Country"]) for r in books if r.get("Title") and r.get("Country")} - {''}
(assets / "ledger.json").write_text(json.dumps({"sheet":sheet, "aliases":alias,
    "books":len([r for r in books if r.get("Title") and r.get("Country")]), "countries":len(countries)}))

