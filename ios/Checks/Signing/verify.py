"""Verify ad-hoc signatures and the entitlements actually linked for Simulator."""

import json
import os
from pathlib import Path
import plistlib
import re
import shlex
import struct
import subprocess
import sys


def simulator_sections(data, architecture):
    """Read the native 64-bit Mach-O slice, including an Xcode universal binary."""
    cpu = {"arm64": 0x0100000C, "x86_64": 0x01000007}[architecture]
    magic = data[:4]
    fat = {b"\xca\xfe\xba\xbe": (">", False), b"\xbe\xba\xfe\xca": ("<", False),
           b"\xca\xfe\xba\xbf": (">", True), b"\xbf\xba\xfe\xca": ("<", True)}
    if magic in fat:
        endian, wide = fat[magic]
        count = struct.unpack_from(endian + "I", data, 4)[0]
        layout = endian + ("IIQQII" if wide else "IIIII")
        width = struct.calcsize(layout)
        if count > 64 or 8 + count * width > len(data):
            raise ValueError("Invalid universal Mach-O architecture table.")
        slices = [struct.unpack_from(layout, data, 8 + index * width) for index in range(count)]
        matches = [item for item in slices if item[0] == cpu]
        if len(matches) != 1:
            raise ValueError("Expected exactly one native Simulator architecture.")
        offset, size = matches[0][2:4]
        if offset + size > len(data):
            raise ValueError("Universal Mach-O slice exceeds the file.")
        data = data[offset:offset + size]
    if len(data) < 32 or data[:4] != b"\xcf\xfa\xed\xfe":
        raise ValueError("Expected a little-endian 64-bit Simulator Mach-O.")
    header = struct.unpack_from("<8I", data)
    if header[1] != cpu:
        raise ValueError("Mach-O architecture differs from the runner architecture.")
    cursor, end = 32, 32 + header[5]
    if end > len(data) or header[4] > header[5] // 8:
        raise ValueError("Invalid Mach-O load-command bounds.")
    sections = {}
    for _ in range(header[4]):
        if cursor + 8 > end:
            raise ValueError("Truncated Mach-O load command.")
        command, length = struct.unpack_from("<II", data, cursor)
        if length < 8 or cursor + length > end:
            raise ValueError("Invalid Mach-O load-command size.")
        if command == 0x19:  # LC_SEGMENT_64
            if length < 72:
                raise ValueError("Truncated Mach-O segment.")
            count = struct.unpack_from("<I", data, cursor + 64)[0]
            if 72 + 80 * count > length:
                raise ValueError("Truncated Mach-O section table.")
            for index in range(count):
                section = cursor + 72 + 80 * index
                name = data[section:section + 16].rstrip(b"\0")
                segment = data[section + 16:section + 32].rstrip(b"\0")
                if segment == b"__TEXT" and name in (b"__entitlements", b"__ents_der"):
                    size = struct.unpack_from("<Q", data, section + 40)[0]
                    offset = struct.unpack_from("<I", data, section + 48)[0]
                    if not size or offset + size > len(data) or name in sections:
                        raise ValueError("Invalid or duplicated Simulator entitlement section.")
                    sections[name] = data[offset:offset + size]
        cursor += length
    if cursor != end:
        raise ValueError("Mach-O load-command length mismatch.")
    return sections


def validate_identifier(entitlements, bundle_id):
    identifier = entitlements.get("application-identifier")
    if not isinstance(identifier, str) or not identifier or "$(" in identifier or "*" in identifier:
        raise ValueError("Missing or unresolved Simulator application-identifier.")
    if identifier != bundle_id:
        suffix = "." + bundle_id
        prefix = identifier[:-len(suffix)] if identifier.endswith(suffix) else ""
        if not re.fullmatch(r"[A-Z0-9]{10}", prefix):
            raise ValueError("Simulator application-identifier does not match the bundle identifier.")
    return identifier


def main():
    products, output = (Path(value).expanduser().resolve() for value in sys.argv[1:])
    if not products.is_dir() or not output.is_dir():
        raise SystemExit("Simulator signing check requires existing products and artifact directories.")
    architecture = os.uname().machine
    targets = (
        ("KurierX", "KurierX.app", True),
        ("KurierXPortal", "KurierXPortal.app", True),
        ("KurierXBroadcast", "KurierXPortal.app/PlugIns/KurierXBroadcast.appex", True),
        ("InteractionRunner", "KXInteractionTests-Runner.app", False),
        ("InteractionTests", "KXInteractionTests-Runner.app/PlugIns/KXInteractionTests.xctest", False),
    )
    report = {"architecture": architecture, "products": str(products), "status": "failed", "bundles": []}
    with (output / "simulator-signing.log").open("w") as log:
        def command(arguments, timeout):
            log.write("$ " + shlex.join(arguments) + "\n")
            log.flush()
            result = subprocess.run(arguments, text=True, capture_output=True, timeout=timeout)
            log.write(result.stdout + result.stderr)
            log.flush()
            if result.returncode:
                raise ValueError(f"Signature check exited {result.returncode}: {shlex.join(arguments)}")
            return result.stdout + result.stderr

        for name, relative, needs_keychain_identity in targets:
            bundle = products / relative
            item = {"name": name, "path": str(bundle), "status": "failed"}
            report["bundles"].append(item)
            try:
                info = plistlib.loads((bundle / "Info.plist").read_bytes())
                executable, bundle_id = info.get("CFBundleExecutable"), info.get("CFBundleIdentifier")
                if not isinstance(executable, str) or not executable or Path(executable).name != executable:
                    raise ValueError("Invalid bundle executable name.")
                if not isinstance(bundle_id, str) or not re.fullmatch(r"[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+", bundle_id):
                    raise ValueError("Invalid bundle identifier.")
                item["identifier"] = bundle_id
                command(["/usr/bin/codesign", "--verify", "--deep", "--strict", str(bundle)], 15)
                details = command(["/usr/bin/codesign", "--display", "--verbose=4", str(bundle)], 5)
                if "Signature=adhoc" not in details:
                    raise ValueError("Expected Xcode Sign to Run Locally (ad-hoc) signature.")
                item["signature"] = "adhoc; verified"
                if needs_keychain_identity:
                    # Simulator reads linked entitlements, not merely the code-signature dump.
                    sections = simulator_sections((bundle / executable).read_bytes(), architecture)
                    if b"__entitlements" not in sections or b"__ents_der" not in sections:
                        raise ValueError("Missing Xcode-linked Simulator XML/DER entitlement sections.")
                    entitlements = plistlib.loads(sections[b"__entitlements"].rstrip(b"\0"))
                    item["application_identifier"] = validate_identifier(entitlements, bundle_id)
                    item["simulated_der_bytes"] = len(sections[b"__ents_der"])
                    (output / f"simulator-signing-{name}-entitlements.plist").write_bytes(plistlib.dumps(entitlements))
                # XCTest's runner is an Xcode template, not one of our linked app executables.
                # Its signature and product metadata are required; its template sections are not rewritten.
                item["status"] = "passed"
            except Exception as error:
                item["error"] = str(error)
                log.write(f"FAILED {name}: {type(error).__name__}: {error}\n")
                log.flush()
    report["status"] = "passed" if all(item["status"] == "passed" for item in report["bundles"]) else "failed"
    (output / "simulator-signing.json").write_text(json.dumps(report, indent=2) + "\n")
    for item in report["bundles"]:
        print(f"Simulator signing {item['name']}: {item['status']}" + (" — " + item["error"] if "error" in item else ""))
    return 0 if report["status"] == "passed" else 1


if __name__ == "__main__":
    sys.exit(main())
