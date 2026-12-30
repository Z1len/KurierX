#!/bin/bash
# Non-interactive check for an isolated CI simulator. No sign-in, camera or external account.
set -euo pipefail
test -d "$RUNNER_TEMP"

# Compile before boot: compiling Swift while a cold Intel simulator starts can
# consume most of the step budget. FileHandle preserves OCR output on failure.
cat > "$RUNNER_TEMP/simulator-visible-ui.swift" <<'SWIFT'
import Foundation
import Vision

func emit(_ message: String) {
    FileHandle.standardOutput.write(Data((message + "\n").utf8))
}
let phase = CommandLine.arguments[2]
do {
    let request = VNRecognizeTextRequest()
    request.recognitionLevel = .accurate
    request.usesLanguageCorrection = false
    request.minimumTextHeight = 0.006 // Include the small bottom tab labels.
    let supported = try request.supportedRecognitionLanguages()
    emit("OCR languages: \(supported.joined(separator: ", "))")
    guard supported.contains("ru-RU"), supported.contains("en-US") else {
        emit("Runner Vision does not support the languages required by this UI check.")
        exit(3)
    }
    request.recognitionLanguages = ["ru-RU", "en-US"]
    try VNImageRequestHandler(url: URL(fileURLWithPath: CommandLine.arguments[1])).perform([request])
    let lines = (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }
    emit(lines.joined(separator: "\n"))
    let text = lines.joined(separator: " ").folding(options: [.caseInsensitive, .diacriticInsensitive], locale: Locale(identifier: "ru_RU"))
        .filter { $0.isLetter || $0.isNumber }
    let homeLabels = ["calendar", "photos", "camera", "settings", "fitness", "watch", "contacts", "files", "mail", "maps", "notes", "clock", "appstore"]
    let home = homeLabels.filter { text.contains($0) }.count >= 2
    if phase == "springboard" {
        emit("SpringBoard ready: \(home)")
        exit(home ? 0 : 1)
    }
    let expected = phase == "first-launch" ? ["какпользоваться", "понятноначатьработу", "начнисмену"] : ["fuelfinder", "смена", "трасса"]
    let found = expected.filter { text.contains($0) }
    emit("UI \(phase): \(found.count)/\(expected.count) expected labels visible: \(found.joined(separator: ", "))")
    // Preserve the gates: tutorial on first launch, tab bar on control launch.
    let passed = phase == "first-launch" ? found.contains("какпользоваться") && found.count >= 2 : found.contains("fuelfinder") && found.count >= 2
    if !passed { emit("Expected app UI not visible. SpringBoard visible: \(home)") }
    exit(passed ? 0 : home ? 4 : 1)
} catch {
    emit("Vision check failed: \(error)")
    exit(3)
}
SWIFT

python3 - <<'PY'
from pathlib import Path
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import time

out = Path(os.environ["RUNNER_TEMP"])
app = Path.home() / "kx-derived/Build/Products/Debug-iphonesimulator/KurierX.app"
bundle = "cz.courierledger.ios"
began = time.monotonic()
started = time.time()
# Total work plus diagnostics/cleanup stays below the workflow's 14-minute step.
work_deadline = began + 750
phase = "simulator"
device_id = None
app_pid = None
failed = True
phase_failures = []
diagnosed = set()

class CheckFailure(RuntimeError):
    pass

def note(message):
    line = f"[{time.monotonic() - began:6.1f}s] {message}"
    print(line, flush=True)
    with (out / f"{phase}-runtime.log").open("a") as stream:
        stream.write(line + "\n")

def stop_process(process):
    # Kill the command's own group, including a child retaining an output pipe.
    # This never targets CoreSimulator's daemon or an unrelated simulator.
    try:
        os.killpg(process.pid, signal.SIGTERM)
    except ProcessLookupError:
        pass
    try:
        process.wait(timeout=1)
    except subprocess.TimeoutExpired:
        pass
    try:
        os.killpg(process.pid, signal.SIGKILL)
    except ProcessLookupError:
        pass

def run(command, seconds, artifact=None, append=False, deadline=None):
    remaining = (work_deadline if deadline is None else deadline) - time.monotonic()
    if remaining <= 0:
        raise CheckFailure("Simulator check exhausted its bounded time budget.")
    timeout = min(seconds, remaining)
    process = subprocess.Popen(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                               stderr=subprocess.STDOUT, text=True, errors="replace", start_new_session=True)
    try:
        output, _ = process.communicate(timeout=timeout)
        code = process.returncode
    except subprocess.TimeoutExpired as error:
        stop_process(process)
        try:
            output, _ = process.communicate(timeout=2)
        except subprocess.TimeoutExpired:
            partial = error.output or ""
            output = partial.decode(errors="replace") if isinstance(partial, bytes) else partial
        output += f"\nCommand timed out after {timeout:.1f}s: {command[0]}\n"
        code = 124
    except BaseException:
        stop_process(process)
        raise
    target = artifact or out / f"{phase}-runtime.log"
    with target.open("a" if append or artifact is None else "w") as stream:
        stream.write(output)
    return subprocess.CompletedProcess(command, code, output)

def require(result, description):
    if result.returncode != 0:
        raise CheckFailure(f"{description} failed (exit {result.returncode}); see {phase} artifacts.")
    return result.stdout.strip()

def alive(pid):
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False

def capture(name, deadline):
    path = out / f"{name}.png"
    result = run(["xcrun", "simctl", "io", device_id, "screenshot", str(path)], 30, deadline=deadline)
    return path if result.returncode == 0 and path.is_file() and path.stat().st_size > 64 else None

def visible(path, check_phase, deadline, seconds=35):
    return run([str(out / "simulator-visible-ui"), str(path), check_phase], seconds,
               artifact=out / f"{phase}-ui.txt", deadline=deadline)

def wait_for_springboard():
    deadline = min(work_deadline, time.monotonic() + 90)
    while time.monotonic() < deadline:
        frame = capture("simulator-springboard", deadline)
        if frame:
            result = visible(frame, "springboard", deadline, seconds=60)
            if result.returncode == 0:
                note("SpringBoard rendered and passed the readiness text check.")
                return
            if result.returncode == 3:
                raise CheckFailure("The runner's Vision checker failed before launching KurierX.")
        time.sleep(min(2, max(0, deadline - time.monotonic())))
    raise CheckFailure("Simulator did not produce a ready SpringBoard before app launch.")

def launch(arguments, foreground=False, control=False, deadline=None):
    note("Requesting foreground for the same live app" if foreground else f"Launching {phase}")
    options = ["--terminate-running-process"] if control else []
    result = run(["xcrun", "simctl", "launch", *options, device_id, bundle, *arguments], 45,
                 artifact=out / f"{phase}-launch.log", append=foreground, deadline=deadline)
    require(result, "simctl launch")
    match = re.search(re.escape(bundle) + r":\s*(\d+)\b", result.stdout)
    if not match:
        raise CheckFailure("simctl launch did not return an application PID.")
    return int(match.group(1))

def check_launch(check_phase, arguments, wait_seconds):
    global phase, app_pid
    phase = check_phase
    previous_pid = app_pid
    # The control launch has its own process and argument-domain preferences,
    # even when the normal first launch has failed or stayed on SpringBoard.
    app_pid = launch(arguments, control=check_phase == "shift")
    if check_phase == "shift" and app_pid == previous_pid:
        raise CheckFailure("The control launch reused the first-launch process.")
    note(f"Application PID {app_pid}; waiting for the required {phase} UI.")
    deadline = min(work_deadline, time.monotonic() + wait_seconds)
    attempt = 0
    foreground_requested = False
    while time.monotonic() < deadline:
        if not alive(app_pid):
            raise CheckFailure(f"KurierX PID {app_pid} exited before the required UI appeared.")
        frame = capture(phase, deadline)
        attempt += 1
        if frame:
            if attempt == 1:
                shutil.copy2(frame, out / f"{phase}-first-frame.png")
            result = visible(frame, phase, deadline)
            note(f"{phase} visible-UI attempt {attempt}: exit {result.returncode}")
            if result.returncode == 0:
                if not alive(app_pid):
                    raise CheckFailure("KurierX exited after its UI check.")
                note(result.stdout.rstrip().splitlines()[-1])
                return
            if result.returncode == 3:
                raise CheckFailure("The runner's Vision checker failed while inspecting the app.")
            if result.returncode == 4 and not foreground_requested:
                # A live background launch gets one foreground request. Never hide
                # a crash by terminating/relaunching or accepting another PID.
                if not alive(app_pid):
                    raise CheckFailure("KurierX exited while SpringBoard was visible.")
                requested_pid = launch(arguments, foreground=True, deadline=deadline)
                if requested_pid != app_pid:
                    raise CheckFailure("The foreground request restarted KurierX with another PID.")
                foreground_requested = True
        time.sleep(min(3, max(0, deadline - time.monotonic())))
    raise CheckFailure(f"Required {phase} UI did not appear within {wait_seconds}s (PID {app_pid}).")

def diagnostics():
    deadline = time.monotonic() + 35
    note("Collecting bounded startup diagnostics.")
    frame = out / f"{phase}.png"
    if frame.exists():
        shutil.copy2(frame, out / f"{phase}-failure.png")
    elif device_id:
        capture(f"{phase}-failure", min(deadline, time.monotonic() + 6))
    if app_pid:
        run(["ps", "-p", str(app_pid), "-o", "pid,ppid,%cpu,%mem,etime,state,command"], 3, deadline=deadline)
        if alive(app_pid):
            run(["sample", str(app_pid), "2", "1", "-file", str(out / f"{phase}-sample-runtime.log")], 8, deadline=deadline)
    if device_id:
        run(["xcrun", "simctl", "spawn", device_id, "launchctl", "list"], 5, deadline=deadline)
        run(["xcrun", "simctl", "spawn", device_id, "log", "show", "--style", "compact", "--last", "3m",
             "--predicate", 'process == "KurierX" OR eventMessage CONTAINS[c] "cz.courierledger.ios"'], 10, deadline=deadline)
    roots = [Path.home() / "Library/Logs/DiagnosticReports"]
    if device_id:
        roots.append(Path.home() / f"Library/Developer/CoreSimulator/Devices/{device_id}/data/Library/Logs/CrashReporter")
    for root in roots:
        for path in root.glob("KurierX*"):
            if time.monotonic() >= deadline:
                return
            if path.is_file() and path.suffix in {".ips", ".crash"} and path.stat().st_mtime >= started - 5:
                destination = out / f"{phase}-crashes" / root.name
                destination.mkdir(parents=True, exist_ok=True)
                shutil.copy2(path, destination / path.name)

def interrupted(signum, _):
    raise CheckFailure(f"Simulator check interrupted by signal {signum}.")

signal.signal(signal.SIGTERM, interrupted)
signal.signal(signal.SIGINT, interrupted)

try:
    if not app.is_dir():
        raise CheckFailure(f"Built app is missing: {app}")
    note("Compiling the native visible-UI verifier before simulator boot.")
    require(run(["xcrun", "swiftc", str(out / "simulator-visible-ui.swift"), "-o", str(out / "simulator-visible-ui")], 120), "Vision verifier compilation")
    catalog = json.loads(require(run(["xcrun", "simctl", "list", "-j", "devices", "available"], 15), "Simulator inventory"))["devices"]
    runtimes = sorted((key for key in catalog if ".iOS-" in key), key=lambda key: (".iOS-18-" in key, key), reverse=True)
    available = [(item, runtime) for runtime in runtimes for item in catalog[runtime] if item["name"].startswith("iPhone")]
    if not available:
        raise CheckFailure("No available iPhone simulator runtime.")
    device, runtime = next((entry for entry in available if entry[0]["name"].endswith(" Pro")), available[0])
    device_id = require(run(["xcrun", "simctl", "create", f"KurierX launch check {os.getpid()}", device["deviceTypeIdentifier"], runtime], 20), "Simulator creation")
    note(f"Starting isolated {device['name']} on {runtime}: {device_id}")
    require(run(["xcrun", "simctl", "boot", device_id], 20), "Simulator boot")
    run(["open", "-a", "Simulator", "--args", "-CurrentDeviceUDID", device_id], 15)
    require(run(["xcrun", "simctl", "bootstatus", device_id, "-b"], 390), "Simulator boot readiness")
    wait_for_springboard()
    note("Installing the built application.")
    require(run(["xcrun", "simctl", "install", device_id, str(app)], 150), "Application installation")
    for check_phase, arguments, wait_seconds in (
        ("first-launch", [], 150),
        ("shift", ["-kxGuideSeen", "YES", "-kxSplash", "NO"], 90),
    ):
        phase = check_phase
        if time.monotonic() >= work_deadline:
            phase_failures.append((phase, "No remaining time for this independent launch check."))
            note(f"FAILED: {phase_failures[-1][1]}")
            continue
        try:
            check_launch(check_phase, arguments, wait_seconds)
        except Exception as error:
            phase_failures.append((phase, str(error)))
            note(f"FAILED: {error}")
            # Preserve the normal-start evidence before the independent control
            # process replaces it. A passing control never erases this failure.
            try:
                diagnostics()
            except Exception as diagnostic_error:
                note(f"Diagnostics incomplete: {diagnostic_error}")
            diagnosed.add(phase)
    failed = bool(phase_failures)
    if failed:
        note("Failed launch checks: " + ", ".join(item[0] for item in phase_failures))
    else:
        note("Both required application screens passed on the isolated simulator.")
except Exception as error:
    note(f"FAILED: {error}")
finally:
    if failed and phase not in diagnosed:
        try:
            diagnostics()
        except Exception as error:
            note(f"Diagnostics incomplete: {error}")
    if device_id:
        cleanup_deadline = time.monotonic() + 20
        for command in ("shutdown", "delete"):
            try:
                run(["xcrun", "simctl", command, device_id], 9, deadline=cleanup_deadline)
            except Exception as error:
                note(f"Simulator cleanup: {error}")
sys.exit(1 if failed else 0)
PY
