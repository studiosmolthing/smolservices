# Private Tiny CEO on a VM

A real HTTPS preview that does not rely on an editor or Codespaces being open. This is **private, synthetic play data only**, not the CEO's original office or an unrestricted public demo.

```
Phone / PWA   →   HTTPS Caddy (password)   →   office-app
                                             ├─ graphql-service → platform-service
                                             └─ platform-service → MySQL
                                                event-worker ↗
```

## 1. Choose a host

- Ubuntu 24.04 ARM64 or x86-64 VM, at least 2 vCPU, 12 GB RAM, 50 GB disk.
- One option: Oracle Cloud's [Always Free resources](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm). Verify that the selected shape, storage, IP and network stay within the free entitlement before provisioning. Capacity is not guaranteed; free idle instances may be reclaimed. Do not upgrade billing automatically.
- Install [Docker Engine and Compose](https://docs.docker.com/engine/install/ubuntu/) (Compose v2.24.4 or newer) and Python 3. Use an SSH key; allow SSH only from your administrative IP.
- Point a domain/hostname you control at the VM's public IP. Caddy [automatically provisions HTTPS](https://caddyserver.com/docs/automatic-https) with reachable TCP 80/443. Open nothing else publicly. Do not expose 3306, 8080, 8081 or 9090. Remove a stale IPv6 DNS record if the VM lacks IPv6.
- Keep repository access private; use a read-only [GitHub deploy key](https://docs.github.com/en/authentication/connecting-to-github-with-ssh/managing-deploy-keys). Do not copy a personal credential into the VM or store it in the repo.

### ARM check

On the VM, check the exact image tags, rather than assuming Docker can pull ARM images:

```sh
uname -m
for image in mysql:26.10.0.1 maven:3.10.0-eclipse-temurin-27 eclipse-temurin:27-jre node:26-alpine nginx:alpine caddy:2.11.9-alpine; do
  docker buildx imagetools inspect "$image" | grep -E 'Name:|Platform:'
done
```

Look for `linux/arm64` on ARM, or `linux/amd64` on x86. Official image metadata confirms ARM64 for [MySQL](https://github.com/docker-library/official-images/blob/master/library/mysql), [Temurin](https://github.com/docker-library/official-images/blob/master/library/eclipse-temurin), [Node](https://github.com/docker-library/official-images/blob/master/library/node), [nginx](https://github.com/docker-library/official-images/blob/master/library/nginx) and [Caddy](https://github.com/docker-library/official-images/blob/master/library/caddy). The exact older pinned [Maven](https://github.com/docker-library/official-images/blob/master/library/maven) tag and the complete ARM build remain to verify. If an image or native dependency is unavailable on ARM, stop and address compatibility; do not silently switch product versions or pay for a VM.

## 2. Configure a new private office

On the VM, from the cloned repository's `tiny-ceo` directory:

```sh
# Enter a long, unique password interactively; keep the password in your password manager.
docker run --rm -it caddy:2.11.9-alpine caddy hash-password
```

The result is a bcrypt hash. Create the configuration **once** (it will refuse to overwrite an existing file). Use the real hostname without scheme, port or path; paste the hash, not the plaintext password.

```sh
(
  set -eu -o noclobber
  umask 077
  read -r -p 'HTTPS hostname: ' host
  read -r -s -p 'Paste bcrypt hash: ' hash
  printf '\n'
  {
    printf 'TINY_CEO_HOST=%s\n' "$host"
    printf "TINY_CEO_BASIC_HASH='%s'\n" "$hash"
    printf 'DB_PASSWORD=%s\n' "$(openssl rand -hex 32)"
    printf 'DB_ROOT_PASSWORD=%s\n' "$(openssl rand -hex 32)"
    printf 'WORKER_TOKEN=%s\n' "$(openssl rand -hex 32)"
  } > .env.vm
)
bash run-vm.sh check
```

- `.env.vm` is ignored by Git and Docker builds. Keep mode 600 and back it up securely; the database passwords must remain consistent with the named volume.
- The private VM has a separate Compose project/volume, `tiny-ceo-vm_mysql-data`. Do not import the original office or existing account data.
- `COOKIE_SECURE=true`, exact HTTPS origin, public demo off and Google CEO login disabled are fixed by the VM override. The edge username is `ceo`; this is separate from the app's future Google sign-in.
- Keep the password unique and do not share it, its hash, or the .env file in chat, URLs, logs or source.

## 3. Launch the preview

Confirm the external IP and hostname, disk space, free-tier capacity and firewall before starting. Then:

```sh
bash run-vm.sh up
bash run-vm.sh ps
```

Caddy protects every path and automatically renews HTTPS certificates. The backend and gRPC/MySQL have no host ports; Caddy shares only the office ingress network. The Compose override includes restart policies, runtime resource bounds and rotating container logs.

## 4. Verify and test on the phone

Verify a trusted HTTPS certificate (never bypass certificate warnings). Substitute your actual hostname:

```sh
curl -I http://your-hostname.example.com/
curl -sS -o /dev/null -w '%{http_code}\n' https://your-hostname.example.com/
curl --user ceo --fail https://your-hostname.example.com/health/ready
```

- Plain HTTP redirects to HTTPS; an unauthenticated HTTPS request returns **401**. The last command prompts for your password and returns a successful readiness response.
- In Safari, open the HTTPS URL, enter the preview username/password, test Recruit → Online → Ask a birb → Accept and reply. Then Share → Add to Home Screen. Launch from the icon and verify tap interactions and layout. The installed app might prompt again for the preview login; real iPhone installation must be checked on device.
- Test a fresh unauthenticated browser: the entire app and API must return 401. Use fictional data only. Offline mode caches the UI shell, not the private data; changes require the backend.

## 5. Maintain safely

```sh
bash run-vm.sh guard
bash run-vm.sh ps
# After reviewing and approving a GitHub PR, pull the reviewed commit and rebuild:
git pull --ff-only
bash run-vm.sh up
# Pause safely; database and certificate volumes remain:
bash run-vm.sh stop
```

- Keep automatic Docker startup enabled after host reboot. Enable the [VM resource and availability guard](vm-operations.md); it can stop this preview at 75% disk or inode usage without deleting any volume. Log rotation does not bound MySQL data. Back up the data volume separately and test restoration.
- Do not use `down -v` or remove volumes, even for deployment retries.
- Hosted URL, actual allocation, trusted certificate, ARM build and iPhone install are not verified until the VM and hostname are connected. The CI test uses a disposable local TLS CA; it is not proof of public ACME or real iOS support.
- This is a manual pull-and-rebuild deployment. CI builds and tests the code; it does not push live changes until the deployment account, secret rotation, backup and rollback are configured.

## Public demo remains a separate gate

The shared password is appropriate for a limited private preview, not broad public access. For public play, complete the [public demo safety requirements](public-demo-safety.md), including enabling and verifying outbox retention, the host guard, alerts and stop controls; use a separate synthetic deployment and verify real guest isolation, HTTPS and load controls before removing the edge password. Never expose the original office.
