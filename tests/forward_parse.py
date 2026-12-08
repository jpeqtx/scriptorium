#!/usr/bin/env python3
"""Port-forwarding spec parser — reference + battery.

A profile's forwarding spec is one string,
"localPort:host:remotePort". parse_forward_spec
mirrors parseForwardSpec in TerminalActivity.kt.

Run: python3 forward_parse.py
"""

import sys


def parse_forward_spec(text):
    parts = text.strip().split(":")
    if len(parts) != 3:
        return None
    try:
        local = int(parts[0].strip())
    except ValueError:
        return None
    host = parts[1].strip()
    try:
        remote = int(parts[2].strip())
    except ValueError:
        return None
    if not (1 <= local <= 65535) or not (1 <= remote <= 65535):
        return None
    if not host or any(c.isspace() for c in host):
        return None
    return (local, host, remote)


failures = []


def check(name, cond):
    if cond:
        print(f"  ok: {name}")
    else:
        failures.append(name)
        print(f"  FAIL: {name}")


check("plain spec",
      parse_forward_spec("2323:192.168.10.101:23") ==
      (2323, "192.168.10.101", 23))
check("hostname host",
      parse_forward_spec("8080:example.internal:80") ==
      (8080, "example.internal", 80))
check("surrounding spaces trimmed",
      parse_forward_spec(" 2323 : 192.168.10.101 : 23 ") ==
      (2323, "192.168.10.101", 23))
check("empty is invalid", parse_forward_spec("") is None)
check("two parts invalid", parse_forward_spec("2323:23") is None)
check("four parts invalid",
      parse_forward_spec("1:2:3:4") is None)
check("empty host invalid", parse_forward_spec("2323::23") is None)
check("space in host invalid",
      parse_forward_spec("2323:my host:23") is None)
check("port zero invalid", parse_forward_spec("0:h:23") is None)
check("port too large invalid",
      parse_forward_spec("2323:h:65536") is None)
check("non-numeric port invalid",
      parse_forward_spec("abc:h:23") is None)
check("trailing colon invalid",
      parse_forward_spec("2323:h:") is None)

if failures:
    print(f"\n{len(failures)} FAILURES")
    sys.exit(1)
print("\nall forward-spec checks passed")
