"""Bounded, local Linux VM checks; never print Docker output, credentials or request data.

Exit codes: 0 healthy, 1 operational warning, 2 disk threshold exceeded,
3 incomplete check. Only a confirmed disk threshold can trigger guard-stop.
"""
import os
import re
import subprocess
import sys
import time

DISK_LIMIT = 75
CPU_LIMIT = 85
MEMORY_LIMIT = 85
APP_SERVICES = {
    "mysql", "platform-service", "graphql-service", "event-worker", "office-app", "caddy"
}
STATUS_LINE = re.compile(r"tinyceo_ingress_status=(429|5[0-9][0-9])")


class CheckUnavailable(Exception):
    """Fixed diagnostic message, without command output."""


def command(args):
    try:
        return subprocess.run(
            args, check=True, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            text=True, timeout=15,
        ).stdout
    except (OSError, subprocess.SubprocessError, UnicodeError):
        raise CheckUnavailable("A required Docker command failed.") from None


def local_docker_host():
    # Docker context takes precedence over DOCKER_HOST. Refuse network sockets:
    # these filesystem measurements are useful only on the Linux runtime host.
    host = None if os.getenv("DOCKER_CONTEXT") else os.getenv("DOCKER_HOST")
    if not host:
        name = command(["docker", "context", "show"]).strip()
        host = command(["docker", "context", "inspect", name,
                        "--format", "{{.Endpoints.docker.Host}}"]).strip()
    if not re.fullmatch(r"unix:///[^\s]+", host):
        raise CheckUnavailable("Run the guard on the VM with its local Docker daemon.")
    return host


def docker_root():
    root = command(["docker", "info", "--format", "{{.DockerRootDir}}"]).strip()
    if not os.path.isabs(root):
        raise CheckUnavailable("Docker data directory was unavailable.")
    return root


def used_percent(used, available):
    if used < 0 or available < 0 or used + available <= 0:
        raise CheckUnavailable("Filesystem or resource capacity unavailable.")
    return 100 * used / (used + available)


def filesystem_usage(path):
    info = os.statvfs(path)
    # Exclude blocks reserved for root from available capacity (df semantics).
    blocks = used_percent(info.f_blocks - info.f_bfree, info.f_bavail)
    inodes = (used_percent(info.f_files - info.f_ffree, info.f_favail)
              if info.f_files else None)
    return blocks, inodes


def check_disk():
    # A remote/unknown daemon is categorically different from a failed disk
    # probe: status 2 must never authorize stopping a remote Compose project.
    host = local_docker_host()
    # Keep this invocation pinned even if the current context changes.
    os.environ.pop("DOCKER_CONTEXT", None)
    os.environ["DOCKER_HOST"] = host
    exceeded = incomplete = False
    # Measure both independently. A failed second check cannot erase a real
    # critical reading on the first filesystem (and vice versa).
    for name, get_path in (("system", lambda: "/"), ("Docker data", docker_root)):
        try:
            blocks, inodes = filesystem_usage(get_path())
        except (OSError, ValueError, CheckUnavailable):
            print(f"WARNING: {name} filesystem check unavailable.")
            incomplete = True
            continue
        inode_report = "n/a" if inodes is None else f"{inodes:.1f}%"
        print(f"{name}: disk {blocks:.1f}%, inodes {inode_report}")
        exceeded |= blocks >= DISK_LIMIT or (inodes is not None and inodes >= DISK_LIMIT)
    if incomplete and not exceeded:
        raise CheckUnavailable("Filesystem checks incomplete.")
    return exceeded


def cpu_ticks(line):
    fields = line.split()
    if len(fields) < 9 or fields[0] != "cpu":
        raise CheckUnavailable("CPU totals unavailable.")
    values = [int(value) for value in fields[1:9]]
    # Guest/guest_nice are already included in user/nice. Treat IO wait as non-active.
    return sum(values), values[3] + values[4]


def read_cpu():
    with open("/proc/stat", encoding="ascii") as stat_file:
        return cpu_ticks(stat_file.readline())


def cpu_percent(before, after):
    total, idle = (after[index] - before[index] for index in range(2))
    if total <= 0 or not 0 <= idle <= total:
        raise CheckUnavailable("CPU interval unavailable.")
    return used_percent(total - idle, idle)


def memory_percent(text):
    values = {}
    for line in text.splitlines():
        key, _, rest = line.partition(":")
        if key in {"MemTotal", "MemAvailable"}:
            values[key] = int(rest.split()[0])
    total = values.get("MemTotal", 0)
    available = values.get("MemAvailable", -1)
    return used_percent(total - available, available)


def ingress_counts(logs):
    limited = errors = 0
    for line in logs.splitlines():
        match = STATUS_LINE.fullmatch(line.strip())
        if match:
            if match.group(1) == "429":
                limited += 1
            else:
                errors += 1
    return limited, errors


def observations(compose):
    before = read_cpu()
    time.sleep(1)
    cpu = cpu_percent(before, read_cpu())
    with open("/proc/meminfo", encoding="ascii") as memory_file:
        memory = memory_percent(memory_file.read())
    print(f"host: CPU busy {cpu:.1f}%, RAM used {memory:.1f}% (one sample)")
    warning = cpu >= CPU_LIMIT or memory >= MEMORY_LIMIT
    if warning:
        print("WARNING: CPU or memory pressure; confirm across repeated samples.")

    running = set(command(compose + ["ps", "--status", "running", "--services"]).split())
    if not APP_SERVICES <= running:
        print("WARNING: VM preview services are not all running.")
        warning = True
    else:
        try:
            command(compose + ["exec", "-T", "office-app", "wget", "-q", "-T", "5",
                               "-O", "/dev/null", "http://127.0.0.1/health/ready"])
            print("private office readiness: reachable via nginx")
        except CheckUnavailable:
            print("WARNING: nginx-to-platform readiness failed.")
            warning = True

    # Collect only fixed status lines; never echo logs. Rotated-away messages
    # may be absent, so these counts are a recent lower bound, not a full SLO.
    limited, errors = ingress_counts(command(
        compose + ["logs", "--since", "5m", "--no-color", "--no-log-prefix", "office-app"]
    ))
    print(f"recent ingress failures: {limited} rate-limited (429), {errors} server errors (5xx)")
    if limited >= 10 or errors >= 3:
        print("WARNING: repeated ingress rejections or errors; investigate.")
        warning = True
    return 1 if warning else 0


def main(argv):
    if argv == ["docker-host"]:
        try:
            # Used internally by run-vm.sh; caller captures the validated socket.
            print(local_docker_host())
            return 0
        except (OSError, ValueError, CheckUnavailable):
            print("WARNING: Local Docker daemon could not be verified.", file=sys.stderr)
            return 3
    if argv == ["disk"]:
        compose = None
    elif len(argv) >= 4 and argv[:2] == ["guard", "--"] and argv[2:4] == ["docker", "compose"]:
        compose = argv[2:]
    else:
        print("Usage: vm-guard.py disk | guard -- docker compose (options)", file=sys.stderr)
        return 3
    try:
        if check_disk():
            print(f"CRITICAL: disk or inodes reached {DISK_LIMIT}%; pause the preview.")
            return 2
        return observations(compose) if compose else 0
    except (OSError, ValueError, IndexError, CheckUnavailable):
        # Never print exception context: Docker errors can include configuration.
        print("WARNING: VM guard could not complete a local check; investigate.", file=sys.stderr)
        return 3


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
