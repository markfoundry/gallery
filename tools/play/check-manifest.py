#!/usr/bin/env python3
"""Checks a MERGED release manifest (the one inside the .aab, as `bundletool dump manifest` prints it) against the reviewed list.

    tools/play/bundletool.sh dump manifest --bundle=app/build/outputs/bundle/release/app-release.aab > tmp/manifest.xml
    python3 tools/play/check-manifest.py tmp/manifest.xml [--reviewed tools/play/release-manifest.reviewed.txt] [--min-target 36]
    python3 tools/play/check-manifest.py --apk-permissions tmp/apk-permissions.txt    # the output of: aapt2 dump permissions app-release.apk

Fails on: a permission added or missing (maxSdkVersion included), a component without an explicit android:exported, an exported
component that is not on the reviewed list (or a library one that lost its guard permission), debuggable or testOnly, allowBackup,
cleartext traffic, a missing data-extraction/backup rule or network security config, a <queries> element, a targetSdk below the Play
minimum, and a foreground service without a type. Python 3 standard library only. Exit code 0 pass, 1 fail, 2 unreadable.
"""
import os
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
HERE = os.path.dirname(os.path.abspath(__file__))


class Result:
    def __init__(self, ok, message):
        self.ok = ok
        self.message = message


def parse_reviewed(text):
    permissions, exported = {}, {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        if parts[0] == "permission":
            permissions[parts[1]] = " ".join(parts[2:])
        elif parts[0] == "exported":
            guard = next((p.split("=", 1)[1] for p in parts[2:] if p.startswith("guarded-by=")), None)
            exported[parts[1]] = guard
        else:
            raise ValueError("unknown line in the reviewed list: " + line)
    return permissions, exported


def permissions_from_aapt2(text):
    """`aapt2 dump permissions app.apk` -> {name: 'maxSdkVersion=N' or ''} (the same shape the manifest check builds)."""
    found = {}
    for line in text.splitlines():
        line = line.strip()
        if not line.startswith("uses-permission"):
            continue
        parts = {}
        for chunk in line.split(":", 1)[1].split():
            if "=" in chunk:
                k, v = chunk.split("=", 1)
                parts[k] = v.strip("'")
        if "name" in parts:
            found[parts["name"]] = ("maxSdkVersion=" + parts["maxSdkVersion"]) if "maxSdkVersion" in parts else ""
    return found


def compare_permissions(have, reviewed_text, label):
    want, _ = parse_reviewed(reviewed_text)
    problems = ["%s: permission not in the reviewed list: %s" % (label, n) for n in sorted(set(have) - set(want))]
    problems += ["%s: reviewed permission missing: %s" % (label, n) for n in sorted(set(want) - set(have))]
    problems += ["%s: permission %s differs ('%s' vs reviewed '%s')" % (label, n, have[n], want[n]) for n in sorted(set(have) & set(want)) if have[n] != want[n]]
    return problems


def attr(el, name):
    return el.get(ANDROID + name)


def check(xml_text, reviewed_text, min_target=None):
    results = []

    def ok(message):
        results.append(Result(True, message))

    def fail(message):
        results.append(Result(False, message))

    root = ET.fromstring(xml_text)
    want_permissions, want_exported = parse_reviewed(reviewed_text)

    have = {}
    for p in root.findall("uses-permission"):
        extra = []
        if attr(p, "maxSdkVersion"):
            extra.append("maxSdkVersion=" + attr(p, "maxSdkVersion"))
        have[attr(p, "name")] = " ".join(extra)
    extra_p = sorted(set(have) - set(want_permissions))
    missing_p = sorted(set(want_permissions) - set(have))
    changed_p = sorted(n for n in set(have) & set(want_permissions) if have[n] != want_permissions[n])
    for n in extra_p:
        fail("permission not in the reviewed list: %s %s" % (n, have[n]))
    for n in missing_p:
        fail("reviewed permission missing from the manifest: " + n)
    for n in changed_p:
        fail("permission %s differs: manifest '%s', reviewed '%s'" % (n, have[n], want_permissions[n]))
    if not (extra_p or missing_p or changed_p):
        ok("%d permissions equal the reviewed list" % len(have))

    app = root.find("application")
    if app is None:
        fail("no <application> element")
        return results
    for flag, bad in (("debuggable", "true"), ("testOnly", "true"), ("allowBackup", "true"), ("usesCleartextTraffic", "true")):
        value = attr(app, flag) or (attr(root, flag) if flag == "testOnly" else None)
        if value == bad:
            fail("application %s=%s" % (flag, bad))
    if attr(app, "allowBackup") != "false":
        fail("application allowBackup must be explicitly false")
    if attr(app, "usesCleartextTraffic") != "false":
        fail("application usesCleartextTraffic must be explicitly false")
    for needed in ("networkSecurityConfig", "dataExtractionRules", "fullBackupContent"):
        if not attr(app, needed):
            fail("application has no " + needed)
    if not any(not r.ok and "application" in r.message for r in results):
        ok("not debuggable, not testOnly, no backup, no cleartext, network and backup rules present")

    if root.find("queries") is not None:
        fail("the manifest has a <queries> element (the app needs none)")
    else:
        ok("no <queries>")

    unguarded, exported_found = [], {}
    for comp in app:
        if comp.tag not in ("activity", "activity-alias", "service", "receiver", "provider"):
            continue
        name = attr(comp, "name")
        value = attr(comp, "exported")
        if value is None:
            fail("component without an explicit android:exported: %s (%s)" % (name, comp.tag))
            continue
        if value == "true":
            exported_found[name] = attr(comp, "permission")
        if comp.tag == "service" and name.endswith("SystemForegroundService") and not attr(comp, "foregroundServiceType"):
            fail("foreground service %s declares no foregroundServiceType" % name)
    for name, guard in sorted(exported_found.items()):
        if name not in want_exported:
            fail("exported component not in the reviewed list: " + name)
        elif want_exported[name] and guard != want_exported[name]:
            fail("exported component %s lost its guard permission %s (has %s)" % (name, want_exported[name], guard))
    for name in sorted(set(want_exported) - set(exported_found)):
        fail("reviewed exported component is not exported any more (update the list): " + name)
    if not any(not r.ok and ("component" in r.message or "guard" in r.message or "foreground" in r.message) for r in results):
        ok("%d exported components, all reviewed, library ones guarded" % len(exported_found))

    sdk = root.find("uses-sdk")
    target = int(attr(sdk, "targetSdkVersion")) if sdk is not None and attr(sdk, "targetSdkVersion") else None
    if min_target is not None:
        if target is None or target < min_target:
            fail("targetSdkVersion %s is below the Play minimum %d" % (target, min_target))
        else:
            ok("targetSdkVersion %d (Play minimum %d)" % (target, min_target))
    return results


def main(argv):
    path, reviewed, min_target, apk_permissions = None, os.path.join(HERE, "release-manifest.reviewed.txt"), None, None
    it = iter(argv)
    for a in it:
        if a == "--apk-permissions":
            apk_permissions = next(it)
        elif a == "--reviewed":
            reviewed = next(it)
        elif a == "--min-target":
            min_target = int(next(it))
        elif a in ("-h", "--help"):
            print(__doc__)
            return 2
        else:
            path = a
    if apk_permissions:
        try:
            with open(apk_permissions, encoding="utf-8") as f, open(reviewed, encoding="utf-8") as g:
                problems = compare_permissions(permissions_from_aapt2(f.read()), g.read(), "apk")
        except (OSError, ValueError) as err:
            print("ERROR  %s" % err)
            return 2
        for p in problems:
            print("FAIL  " + p)
        if not problems:
            print("PASS  apk permissions equal the reviewed list")
        return 1 if problems else 0
    if not path:
        print(__doc__)
        return 2
    try:
        with open(path, encoding="utf-8") as f:
            xml_text = f.read()
        with open(reviewed, encoding="utf-8") as f:
            reviewed_text = f.read()
        results = check(xml_text, reviewed_text, min_target)
    except (OSError, ET.ParseError, ValueError) as err:
        print("ERROR  %s" % err)
        return 2
    for r in results:
        print("%s  %s" % ("PASS" if r.ok else "FAIL", r.message))
    return 0 if all(r.ok for r in results) else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
