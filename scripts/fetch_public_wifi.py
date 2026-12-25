#!/usr/bin/env python3
"""Read the official national CSV; SSID frequency is not proof of auth or credentials."""
import csv,io,sys,urllib.request,collections
url="https://file.localdata.go.kr/file/free_wifi_info/info"
try:
 req=urllib.request.Request(url,headers={"User-Agent":"kr-public-wifi-auto/1.0"})
 raw=urllib.request.urlopen(req,timeout=45).read()
except Exception as e: print("download failed:",e,file=sys.stderr);sys.exit(2)
content=None
for enc in ("utf-8-sig","cp949","euc-kr"):
 try: content=raw.decode(enc);break
 except UnicodeDecodeError: pass
if content is None: print("unknown encoding",file=sys.stderr);sys.exit(2)
reader=csv.DictReader(io.StringIO(content))
cols=[c for c in (reader.fieldnames or []) if any(x in c.lower() for x in ("ssid","무선망명","와이파이ssid","서비스식별자"))]
if not cols: print("SSID column missing:",reader.fieldnames,file=sys.stderr);sys.exit(3)
counts=collections.Counter((r.get(cols[0]) or "").strip() for r in reader);counts.pop("",None)
print("source",url,"column",cols[0],"unique",len(counts))
for ssid,n in counts.most_common(100):print(n,ssid,sep="\t")
print("Frequency does not establish authType, password, RADIUS domain, or current availability.")
