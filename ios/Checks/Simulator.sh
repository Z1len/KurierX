#!/bin/bash
# Non-interactive check on a disposable GitHub runner. No sign-in, camera or external account.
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
func normalized(_ value: String) -> String {
    value.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: Locale(identifier: "ru_RU"))
        .filter { $0.isLetter || $0.isNumber }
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
    let joined = lines.joined(separator: " ")
    let text = normalized(joined)
    let homeLabels = ["calendar", "photos", "camera", "settings", "fitness", "watch", "contacts", "files", "mail", "maps", "notes", "clock", "appstore"]
    let home = homeLabels.filter { text.contains($0) }.count >= 2
    if phase == "springboard" {
        emit("SpringBoard ready: \(home)")
        exit(home ? 0 : 1)
    }
    let expected: [String]
    var forbidden: [String] = []
    var requiredValues: [String] = []
    switch phase {
    case "first-launch": expected = ["какпользоваться", "понятноначатьработу", "начнисмену"]
    case "shift": expected = ["fuelfinder", "смена", "трасса"]
    case "ux-scan-plan":
        expected = ["новаятрасса", "считатьзаказыикилометры", "кспискуклиентов"]
        requiredValues = ["18", "25"]
        forbidden = ["сканироватьсписок", "истори"]
    case "ux-scan-list":
        expected = ["списокклиентов", "плантрассы", "сканироватьсписок", "исправитьплан"]
        forbidden = ["считатьзаказыикилометры"]
    case "ux-scan-review": expected = ["сверкаистории", "совпадения2", "сканироватьисторию", "rohlikpoint"]
    case "ux-order-editor": expected = ["сверкадоставки", "сохранитьсверку", "удалитьзаказ"]
    case "ux-more": expected = ["еще", "мойпрогресс", "аккаунт"]
    case "ux-reports": expected = ["день", "месяц", "всевремя"]
    default: emit("Unknown verification screen: \(phase)"); exit(3)
    }
    let found = expected.filter { text.contains(normalized($0)) }
    let unexpected = forbidden.filter { text.contains(normalized($0)) }
    // Match input values as whole tokens so a status-bar time cannot satisfy 18/25.
    let tokens = Set(lines.flatMap { $0.split(whereSeparator: { $0.isWhitespace }).map { String($0) } })
    let missingValues = requiredValues.filter { !tokens.contains($0) }
    // Keep the numeric meaning: 25.0/25,0 km is 25 km, but 250 km is not.
    var listValuesPassed = true
    if phase == "ux-scan-list" {
        let count = joined.range(of: #"(?<!\d)0\s*/\s*18(?!\d)"#, options: .regularExpression) != nil
        let distance = joined.range(of: #"(?i)план\s+трассы\s*[·•.:–-]?\s*25(?:[.,]0+)?\s*км(?!\p{L})"#,
                                    options: .regularExpression) != nil
        listValuesPassed = count && distance
        emit("List values visible: 0/18=\(count), plan 25 km=\(distance)")
    }
    emit("UI \(phase): \(found.count)/\(expected.count) expected labels visible: \(found.joined(separator: ", "))")
    if !unexpected.isEmpty { emit("Unexpected controls on \(phase): \(unexpected.joined(separator: ", "))") }
    if !missingValues.isEmpty { emit("Missing input values on \(phase): \(missingValues.joined(separator: ", "))") }
    // Preserve the gates: tutorial on first launch, tab bar on control launch.
    let labelsPassed: Bool
    if phase == "first-launch" { labelsPassed = found.contains("какпользоваться") && found.count >= 2 }
    else if phase == "shift" { labelsPassed = found.contains("fuelfinder") && found.count >= 2 }
    else { labelsPassed = found.count == expected.count }
    let passed = labelsPassed && unexpected.isEmpty && missingValues.isEmpty && listValuesPassed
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
import shlex
import shutil
import signal
import subprocess
import sys
import time
import traceback

out = Path(os.environ["RUNNER_TEMP"])
app = Path.home() / "kx-derived/Build/Products/Debug-iphonesimulator/KurierX.app"
bundle = "cz.courierledger.ios"
began = time.monotonic()
started = time.time()
# Eight screen checks and native touch tests share one bounded work budget.
# XCTest products are built before this script. The 28-minute workflow step
# also leaves room for diagnostics and cleanup after the verification budget.
work_deadline = began + 1500
phase = "simulator"
last_attempted_phase = phase
device_id = None
booted_here = False
application_installed = False
app_pid = None
failed = True
phase_failures = []
diagnosed = set()
command_sequence = 0
interaction_status = {"status": "not-run", "reason": "Native interaction verification has not been reached."}

class CheckFailure(RuntimeError):
    pass

def note(message):
    line = f"[{time.monotonic() - began:6.1f}s] {message}"
    print(line, flush=True)
    with (out / f"{phase}-runtime.log").open("a") as stream:
        stream.write(line + "\n")

def report_exception(description, error):
    note(f"{description}: {type(error).__name__}: {error}")
    with (out / f"{phase}-exceptions.log").open("a") as stream:
        stream.write(description + "\n")
        stream.write("".join(traceback.format_exception(type(error), error, error.__traceback__)))
        stream.write("\n")

def stop_process(process, description):
    # Only signal the direct child we created. Never signal an Apple helper's
    # process group, escalate privileges, or retry a denied signal another way.
    try:
        if process.poll() is not None:
            return
    except OSError as error:
        report_exception(f"Cannot inspect child PID {process.pid} for {description}", error)
        return
    try:
        process.terminate()
    except ProcessLookupError:
        return
    except OSError as error:
        report_exception(f"Cannot terminate child PID {process.pid} for {description}", error)
        return
    try:
        process.wait(timeout=1)
        return
    except subprocess.TimeoutExpired:
        pass
    except OSError as error:
        report_exception(f"Cannot wait for child PID {process.pid} for {description}", error)
        return
    try:
        process.kill()
        process.wait(timeout=1)
    except ProcessLookupError:
        pass
    except (OSError, subprocess.TimeoutExpired) as error:
        report_exception(f"Cannot finish child PID {process.pid} for {description}", error)

def run(command, seconds, artifact=None, append=False, deadline=None):
    global command_sequence
    remaining = (work_deadline if deadline is None else deadline) - time.monotonic()
    if remaining <= 0:
        raise CheckFailure("Simulator check exhausted its bounded time budget.")
    timeout = min(seconds, remaining)
    command_sequence += 1
    description = f"command {command_sequence:03d}: {shlex.join(command)}"
    command_log = out / f"simulator-command-{command_sequence:03d}.log"
    command_started = time.monotonic()
    note(f"RUN {description}; timeout {timeout:.1f}s; output {command_log.name}")
    process = None
    # A descendant retaining stdout must not keep communicate() waiting for EOF.
    # Output goes straight to disk; wait() observes only the command we spawned.
    with command_log.open("wb") as stream:
        try:
            process = subprocess.Popen(command, stdin=subprocess.DEVNULL, stdout=stream, stderr=subprocess.STDOUT)
            code = process.wait(timeout=timeout)
        except subprocess.TimeoutExpired as error:
            # Record the original command and timeout before attempting cleanup.
            report_exception(f"TIMEOUT {description} (PID {process.pid}, {timeout:.1f}s)", error)
            code = 124
            stop_process(process, description)
        except OSError as error:
            report_exception(f"Cannot execute or wait for {description}", error)
            code = 125
            if process is not None:
                stop_process(process, description)
        except BaseException as error:
            report_exception(f"Interrupted {description}", error)
            if process is not None:
                stop_process(process, description)
            raise
    # Read a bounded snapshot: a detached Apple helper may still own this file.
    with command_log.open("rb") as stream:
        output = stream.read(command_log.stat().st_size).decode(errors="replace")
    if code == 124:
        output += f"\nCommand timed out after {timeout:.1f}s: {shlex.join(command)}\n"
    target = artifact or out / f"{phase}-runtime.log"
    with target.open("a" if append or artifact is None else "w") as stream:
        stream.write(output)
    note(f"END {description}; exit {code}; elapsed {time.monotonic() - command_started:.1f}s")
    return subprocess.CompletedProcess(command, code, output)

def require(result, description):
    if result.returncode != 0:
        raise CheckFailure(f"{description} failed (exit {result.returncode}): {shlex.join(result.args)}")
    return result.stdout.strip()

def alive(pid):
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False
    except PermissionError as error:
        raise CheckFailure(f"Cannot verify whether application PID {pid} is alive: permission denied.") from error

def capture(name, deadline, seconds=60):
    path = out / f"{name}.png"
    pending = out / f"{name}-pending.png"
    pending.unlink(missing_ok=True)
    result = run(["xcrun", "simctl", "io", device_id, "screenshot", str(pending)], seconds, deadline=deadline)
    if result.returncode == 0 and pending.is_file() and pending.stat().st_size > 64:
        pending.replace(path)
        return path
    # A final timed-out RPC must not truncate the preceding useful screenshot.
    pending.unlink(missing_ok=True)
    return None

def visible(path, check_phase, deadline, seconds=35):
    return run([str(out / "simulator-visible-ui"), str(path), check_phase], seconds,
               artifact=out / f"{phase}-ui.txt", deadline=deadline)

def launch(arguments, foreground=False, control=False, deadline=None):
    note("Requesting foreground for the same live app" if foreground else f"Launching {phase}")
    options = ["--terminate-running-process"] if control else []
    result = run(["xcrun", "simctl", "launch", *options, device_id, bundle, *arguments], 90,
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
    app_pid = launch(arguments, control=check_phase != "first-launch")
    if check_phase != "first-launch" and app_pid == previous_pid:
        raise CheckFailure("An independent verification launch reused the previous process.")
    note(f"Application PID {app_pid}; waiting for the required {phase} UI.")
    deadline = min(work_deadline, time.monotonic() + wait_seconds)
    attempt = 0
    visible_frames = 0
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
                visible_frames += 1
                if visible_frames >= 2:
                    note(result.stdout.rstrip().splitlines()[-1])
                    return
                note("Required labels detected; waiting for a second frame after the launch transition.")
            else:
                visible_frames = 0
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
        else:
            visible_frames = 0
        time.sleep(min(3, max(0, deadline - time.monotonic())))
    raise CheckFailure(f"Required {phase} UI did not appear within {wait_seconds}s (PID {app_pid}).")

def diagnostics():
    deadline = time.monotonic() + 35
    note("Collecting bounded startup diagnostics.")
    # Gather host evidence first: simulator RPCs may themselves be unresponsive.
    # Reserve most of the existing 35-second budget for app/simulator evidence.
    # comm records executable names without potentially sensitive arguments.
    host_deadline = min(deadline, time.monotonic() + 8)
    for command in (
        ["uptime"],
        ["vm_stat"],
        ["df", "-h", str(out)],
        ["ps", "-ax", "-o", "pid,ppid,%cpu,%mem,rss,etime,state,comm"],
    ):
        if time.monotonic() >= host_deadline:
            break
        run(command, 2, artifact=out / f"{phase}-host-runtime.log", append=True, deadline=host_deadline)
    frame = out / f"{phase}.png"
    if frame.exists():
        shutil.copy2(frame, out / f"{phase}-failure.png")
    elif device_id:
        capture(f"{phase}-failure", min(deadline, time.monotonic() + 6))
    if app_pid:
        run(["ps", "-p", str(app_pid), "-o", "pid,ppid,%cpu,%mem,etime,state,comm"], 3, deadline=deadline)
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
    if os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted":
        raise CheckFailure("This check only changes an app installation on a disposable GitHub-hosted runner.")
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
    # Use the runner's standard device, as the original successful baseline did.
    # Do not create another OS migration or erase/delete a simulator's contents.
    device_id = device["udid"]
    note(f"Using GitHub runner {device['name']} on {runtime}: {device_id}")
    if device["state"] != "Booted":
        require(run(["xcrun", "simctl", "boot", device_id], 20), "Simulator boot")
        booted_here = True
    require(run(["xcrun", "simctl", "bootstatus", device_id, "-b"], 390), "Simulator boot readiness")
    # This hosted VM is fresh and no step installs this app before us. Avoid
    # unrelated screenshot/uninstall RPCs while SpringBoard finishes warming.
    # The required first-launch tutorial check also verifies the fresh app state.
    note("Installing the built application.")
    require(run(["xcrun", "simctl", "install", device_id, str(app)], 180), "Application installation")
    application_installed = True
    for check_phase, arguments, wait_seconds in (
        ("first-launch", [], 150),
        ("shift", ["-kxGuideSeen", "YES", "-kxSplash", "NO"], 90),
        # Two complete screenshots plus native Vision checks need more than
        # 45 seconds on the hosted Intel VM: a screenshot took 16s and OCR 10s.
        # Keep both positive frames, the same PID and the global work deadline.
        ("ux-scan-plan", ["-kxVerifyScreen", "scan-plan"], 90),
        ("ux-scan-list", ["-kxVerifyScreen", "scan-list"], 90),
        ("ux-scan-review", ["-kxVerifyScreen", "scan-review"], 90),
        ("ux-order-editor", ["-kxVerifyScreen", "order-editor"], 90),
        ("ux-more", ["-kxVerifyScreen", "more"], 90),
        ("ux-reports", ["-kxVerifyScreen", "reports"], 90),
    ):
        phase = check_phase
        if time.monotonic() >= work_deadline:
            phase_failures.append((phase, "No remaining time for this independent launch check."))
            note(f"FAILED: {phase_failures[-1][1]}")
            continue
        last_attempted_phase = phase
        try:
            check_launch(check_phase, arguments, wait_seconds)
        except Exception as error:
            phase_failures.append((phase, str(error)))
            report_exception(f"FAILED {phase}", error)
            # Preserve the normal-start evidence before the independent control
            # process replaces it. A passing control never erases this failure.
            try:
                diagnostics()
            except Exception as diagnostic_error:
                report_exception("Diagnostics incomplete", diagnostic_error)
            diagnosed.add(phase)
    phase = "interaction"
    if phase_failures:
        reason = "Skipped: required screen verification failed or was not completed."
        interaction_status = {"status": "skipped", "reason": reason}
        phase_failures.append((phase, reason))
        note(reason)
    elif time.monotonic() >= work_deadline:
        reason = "Skipped: no remaining time for native interaction verification."
        interaction_status = {"status": "skipped", "reason": reason}
        phase_failures.append((phase, reason))
        note(reason)
    else:
        last_attempted_phase = phase
        interaction_status = {"status": "running"}
        try:
            # Finish the reports launch before XCTest owns the next process.
            # Keep its PID for diagnostics until termination is confirmed.
            if app_pid is None:
                raise CheckFailure("Cannot hand off to XCTest without the reports application PID.")
            if not alive(app_pid):
                raise CheckFailure(f"Reports application PID {app_pid} exited before the XCTest handoff.")
            note(f"Stopping reports application PID {app_pid} before native interaction verification.")
            require(run(["xcrun", "simctl", "terminate", device_id, bundle], 9,
                        artifact=out / "interaction-handoff.log"), "Reports application termination before XCTest")
            if alive(app_pid):
                raise CheckFailure(f"Reports application PID {app_pid} is still alive after termination; XCTest was not started.")
            note(f"Reports application PID {app_pid} exited; handing launch ownership to XCTest.")
            app_pid = None
            require(run(["env", f"KX_SIMULATOR_UDID={device_id}", "bash", "Checks/Interaction/run.sh"], 480,
                        artifact=out / "interaction-launch.log"), "Native interaction verification")
            if not (out / "interaction-tests.xcresult").is_dir():
                raise CheckFailure("Native interaction verification returned without its required XCTest result bundle.")
            interaction_status = {"status": "passed", "result": "interaction-tests.xcresult"}
            note("Native interaction verification passed on the same runner simulator.")
        except Exception as error:
            interaction_status = {"status": "failed", "reason": str(error)}
            phase_failures.append((phase, str(error)))
            report_exception("FAILED native interaction verification", error)
    failed = bool(phase_failures)
    if failed:
        note("Failed or skipped required checks: " + ", ".join(item[0] for item in phase_failures))
    else:
        note("First launch, home, all six real-screen UI fixtures and native interaction verification passed on the runner simulator.")
except Exception as error:
    report_exception("FAILED", error)
finally:
    if interaction_status["status"] == "running":
        interaction_status = {"status": "failed", "reason": "Native interaction verification was interrupted."}
    (out / "interaction-status.json").write_text(json.dumps(interaction_status, indent=2) + "\n")
    # Skipped phases do not change the app state after the last attempted check.
    # Keep every skipped-phase failure, without collecting the same evidence twice.
    if failed and last_attempted_phase not in diagnosed:
        phase = last_attempted_phase
        try:
            diagnostics()
        except Exception as error:
            report_exception("Diagnostics incomplete", error)
    if device_id:
        cleanup_deadline = time.monotonic() + 20
        commands = []
        if application_installed:
            commands.append(["xcrun", "simctl", "terminate", device_id, bundle])
        if booted_here:
            commands.append(["xcrun", "simctl", "shutdown", device_id])
        for command in commands:
            try:
                run(command, 9, deadline=cleanup_deadline)
            except Exception as error:
                report_exception("Simulator cleanup", error)
sys.exit(1 if failed else 0)
PY
