#!/usr/bin/env python3
import json,re,sys
from pathlib import Path
D=json.loads((Path(__file__).resolve().parents[1]/"data/profiles.json").read_text(encoding="utf-8"))
allowed={"public","transit","municipal","brand","open"}; auth={"EAP_PEAP","WPA2_PSK","OPEN"}; rules={"static","monthly_mm","none"}; statuses={"official_verified","needs_field_verification"}
seen=set(); errors=[]
for i,p in enumerate(D.get("profiles",[])):
 q=f"profiles[{i}]"
 for k in ("id","ssid","displayName","category","provider","authType","tier","identity","password","pwRule","domainSuffix","defaultEnabled","sourceUrl","verificationStatus","notes"):
  if k not in p: errors.append(q+": missing "+k)
 key=(p.get("ssid"),p.get("authType"))
 if key in seen: errors.append(q+": duplicate "+repr(key))
 seen.add(key)
 if p.get("category") not in allowed: errors.append(q+": category")
 if p.get("authType") not in auth: errors.append(q+": authType")
 if str(p.get("tier")) not in {"1","2","3","4"}: errors.append(q+": tier")
 if p.get("pwRule") not in rules: errors.append(q+": pwRule")
 if p.get("verificationStatus") not in statuses: errors.append(q+": verificationStatus")
 if not re.match(r"^https://",str(p.get("sourceUrl",""))): errors.append(q+": sourceUrl")
 if not isinstance(p.get("defaultEnabled"),bool): errors.append(q+": defaultEnabled")
 if str(p.get("tier"))=="1" and (p.get("authType")!="EAP_PEAP" or not str(p.get("domainSuffix") or "").strip()): errors.append(q+": Tier1 requires EAP_PEAP and domainSuffix")
 if str(p.get("tier"))=="2" and p.get("authType")!="WPA2_PSK": errors.append(q+": Tier2 requires WPA2_PSK")
 if str(p.get("tier"))=="4" and p.get("defaultEnabled") is not False: errors.append(q+": Tier4 must default OFF")
 if p.get("authType")=="OPEN" and (p.get("identity") is not None or p.get("password") is not None): errors.append(q+": OPEN credentials forbidden")
for i,p in enumerate(D.get("deprecated",[])):
 if not p.get("ssid") or not p.get("reason") or not str(p.get("sourceUrl","")).startswith("https://"): errors.append("deprecated["+str(i)+"] incomplete")
if errors: print("\n".join(errors));sys.exit(1)
counts={str(t):sum(str(p["tier"])==str(t) for p in D["profiles"]) for t in range(1,5)}
print("PASS:",len(D["profiles"]),"profiles; "+", ".join("Tier "+k+"="+str(v) for k,v in counts.items()))
