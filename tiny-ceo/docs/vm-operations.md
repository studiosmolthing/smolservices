# Private VM operations

**Purpose:** Catch resource pressure and real ingress failures before a small Linux VM runs out of room. No external monitor, extra container or exposed port. This applies to the isolated password-protected VM preview, not a public deployment.

## Checks

Run in the VM's Tiny CEO directory, as the account authorized to use its **local** Docker daemon.

```sh
bash run-vm.sh guard       # inspect and warn; never stop anything
bash run-vm.sh guard-stop  # also stop this project on confirmed disk exhaustion risk
bash run-vm.sh stop        # immediate manual stop switch
```

| Signal | Threshold / action |
| --- | --- |
| System and Docker data filesystems | 75% used blocks **or inodes**: critical; guard-stop pauses only tiny-ceo-vm |
| Host CPU busy | ≥85% over one second: warning; confirm sustained usage |
| Host memory | ≥85% unavailable (Linux MemAvailable): warning |
| Availability | Required containers running and nginx → platform /health/ready succeeds |
| HTTP 429 | ≥10 logged ingress responses in 5 min: warning; check real peer/global budgets |
| HTTP 5xx | ≥3 logged ingress responses in 5 min: warning; investigate platform/gateway |
| Backend errors/trends | Separate [private Prometheus](metrics.md), including HTTP and GraphQL errors |

The startup command checks disk headroom before and after builds. VM runtime commands refuse remote Docker contexts and pin the verified local Unix socket for every operation. The guard reports only aggregates; nginx emits a fixed status-only access line for each 429 or 5xx response, without URLs, IP addresses, identities, cookies or bodies. Request-context nginx error logs are suppressed; raw Docker output is never printed by the guard. The nginx log driver rotates even in the local preview. The last five minutes' counts may omit rotated-out logs. They do not count errors at Caddy before requests reach nginx.

The internal readiness check does **not** verify the public DNS/TLS path or every feature. Verify HTTPS and authenticated readiness separately with the [VM hosting instructions](private-vm-hosting.md#4-verify-and-test-on-the-phone). CPU/memory checks are snapshots; use sustained trends to decide whether to resize, without enabling paid resources automatically.

## Optional recurring local guard

On the dedicated Ubuntu VM, use an operating-system timer. Adjust the user and checkout path to match the real deployment. Create these two files with an administrator:

`/etc/systemd/system/tiny-ceo-guard.service`

```ini
[Unit]
Description=Tiny CEO private preview resource guard
After=docker.service

[Service]
Type=oneshot
User=ubuntu
WorkingDirectory=/home/ubuntu/smolservices/tiny-ceo
ExecStart=/usr/bin/bash ./run-vm.sh guard-stop
TimeoutStartSec=90
```

`/etc/systemd/system/tiny-ceo-guard.timer`

```ini
[Unit]
Description=Check Tiny CEO once a minute

[Timer]
OnBootSec=1min
OnUnitActiveSec=1min
AccuracySec=10s

[Install]
WantedBy=timers.target
```

```sh
sudo systemctl daemon-reload
sudo systemctl enable --now tiny-ceo-guard.timer
sudo journalctl -u tiny-ceo-guard.service -n 20
```

The deploy account must already be authorized for Docker; do not grant Docker access to other accounts for this monitor. This timer writes local journal warnings and failures, **not** phone/Slack alerts. It must be explicitly installed; CI does not install it on a real host. Use `guard` instead of `guard-stop` in ExecStart for notification-only checking.

## Investigate and recover

| Exit | Meaning |
| --- | --- |
| 0 | Check succeeded |
| 1 | Operational warning |
| 2 | Confirmed disk threshold; guard-stop attempts the stop command |
| 3 | Check incomplete; no automatic stop based on unknown measurements |

When disk pressure is confirmed, `guard-stop` stops the six Compose services and retains database, certificate, configuration and other named volumes. Verify state with `bash run-vm.sh ps`; if a stop command fails, investigate the daemon and stop manually. It does not prune Docker, delete outbox records, restart workloads, modify unrelated projects or change VM billing. An incomplete check never implies a healthy VM.

Disable the timer before intentionally closing the preview: `sudo systemctl disable --now tiny-ceo-guard.timer`. Investigate `df -h`, `df -i` and `docker system df`; do not prune or delete volumes blindly. Back up and restore-test data; restart the preview manually with `bash run-vm.sh up` only after restoring enough disk headroom. Re-enable the timer when appropriate.

Tested by the private VM workflow on disposable infrastructure: threshold and parser tests, real HTTPS ingress 429/5xx and nginx readiness; **a real VM timer, public certificate, load budget and alerts delivered off-host still need deployment verification**.
