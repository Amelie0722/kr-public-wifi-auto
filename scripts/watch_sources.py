#!/usr/bin/env python3
import hashlib,json,urllib.request
from pathlib import Path
root=Path(__file__).resolve().parents[1];items=json.loads((root/"data/sources.json").read_text())["sources"]
state=root/"data/source_hashes.json"
try:old=json.loads(state.read_text())
except Exception:old={}
new={}
for item in items:
 try:
  req=urllib.request.Request(item["url"],headers={"User-Agent":"kr-public-wifi-source-watch/1.0"})
  body=urllib.request.urlopen(req,timeout=30).read();digest=hashlib.sha256(body).hexdigest();new[item["id"]]=digest
  print(("CHANGED " if old.get(item["id"]) not in (None,digest) else "OK ")+item["id"]+" "+digest)
 except Exception as e:print("WARN",item["id"],str(e))
state.write_text(json.dumps(new,ensure_ascii=False,indent=2)+"\n")
