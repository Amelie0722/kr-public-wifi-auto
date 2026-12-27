package com.krwifi.auto;
interface IShellRunner { String exec(in String[] argv, long timeoutMs); String probeTofu(); }