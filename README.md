# SLM installer

Installs, updates and removes an [Eclipse SLM](https://github.com/eclipse-slm/slm) on a Docker host. The installer runs
the [ansible-collection-slm](https://github.com/eclipse-slm/ansible-collection-slm) in a container, either from the
command line or from a small web UI. This repository defines which SLM version is installed: the version of the
installer images is the SLM version.

## Download and run the script

```bash
curl -fsSL -o slm-installer.sh https://raw.githubusercontent.com/eclipse-slm/slm-installer/main/slm-installer.sh
chmod +x slm-installer.sh
./slm-installer.sh
```

This installs the current development version (`main`). For a release, take the script of its tag, e.g.
`https://raw.githubusercontent.com/eclipse-slm/slm-installer/1.5.0/slm-installer.sh`.

Alternative with `wget`:

```bash
wget -O slm-installer.sh https://raw.githubusercontent.com/eclipse-slm/slm-installer/main/slm-installer.sh
chmod +x slm-installer.sh
./slm-installer.sh
```

## Modes

- `ui`: starts frontend + backend with Docker Compose. The UI leads through the installation: address of the host,
  features (for example without Grafana), their settings, accounts. It then shows the progress and the log
- `install`: runs non-interactive installer and exits
- `uninstall`: runs non-interactive uninstaller and exits

The UI stack is started with Docker Compose project name `eclipse-slm-installer`. Host name and IP address are prefilled
from the host, or from `SLM_HOSTNAME` and `SLM_IP` if they are set.

## Access to the UI

The installer UI and its API have no authentication, and whoever reaches them can install and uninstall SLM and read
the log of the last job. Secrets that are preset in the environment of the installer are only marked as set and not sent
to the browser. The UI and its API therefore listen only on `127.0.0.1:6060` of the installer host. From another machine,
open an SSH tunnel and use `http://localhost:6060` there:

```bash
ssh -L 6060:localhost:6060 <user>@<installer-host>
```

If a tunnel is not possible, set the bind address (and optionally the port) when starting the UI, e.g. for all
interfaces. Do this only in a trusted network and stop the installer afterwards:

```bash
INSTALLER_UI_BIND_ADDRESS=0.0.0.0 INSTALLER_UI_PORT=6060 ./slm-installer.sh --mode ui
```

The UI answers when it is opened via `localhost`, an IP address or the SLM hostname (`SLM_HOSTNAME`). For any other host
name start it with `INSTALLER_UI_ALLOWED_HOSTS=<name>[,<name>]`.

The installer is not needed once SLM is installed. `Stop installer`, on the first page and after each job, stops it.
Stopping removes the installer containers,
and with them the log of the installation. Start the UI again (`--mode ui`) to uninstall SLM.

## Files with secrets

The installation directory (`INSTALL_DIRECTORY`, default `/opt/eclipse-slm`) holds the passwords and tokens of the
installation: `env.yml` and `deployment/.env` (mode `0600`) and the compose files in `deployment/` (directory mode
`0750`). The directory itself is `0750`, owned by `root`; read the files with `sudo`.

Examples:

```bash
./slm-installer.sh --mode ui
./slm-installer.sh --mode install
./slm-installer.sh --mode uninstall
```

## API endpoints (UI mode)

When running in `ui` mode, the backend is exposed through the frontend under `/api` (same address, see above).

- Swagger UI: `http://localhost:6060/api/docs`
- OpenAPI JSON: `http://localhost:6060/api/openapi.json`
- ReDoc: `http://localhost:6060/api/redoc`

## Installations with installer images before 2026-12-12

Installer images built before 2026-12-12 (including all releases up to 1.4.0) printed passwords, tokens and client
secrets in plain text in the installation log: the generated environment (`ENV`), the Keycloak admin password, client
secrets of the Keycloak clients and the Consul master token. The log is kept in three places, all inside the
installer container:

- the Docker log of the container (`docker logs eclipse-slm-installer-installer-api-1`, or the name you gave the
  container),
- the log of the last job shown in the UI and returned by `GET /api/logs`,
- the artifacts of `ansible-runner` in the container.

If you installed with such an image:

1. Remove the installer container; this deletes all three. In UI mode use `Stop installer` or
   `docker compose -p eclipse-slm-installer down` (this stops only the installer, not SLM). A container started with
   `docker run --rm` is already gone; check that no installer container is left with `docker ps -a`.
2. Delete copies of the log you saved, e.g. output of the terminal, CI job logs or files attached to issues.
3. If the log was shared with anyone or stored where others can read it (CI logs of a public repository, tickets),
   treat the passwords as known: reinstall SLM with new passwords (uninstall, then install with a new `env.yml`).

Newer images hide these values (`no_log`, see
[ansible-collection-slm](https://github.com/eclipse-slm/ansible-collection-slm)). The log levels `DEBUG` and `TRACE`
still print module arguments such as request headers with tokens; use them only for debugging and do not share such a
log.

## Repository layout

| Directory | Content |
|---|---|
| `slm-installer.sh`, `docker-compose.yml` | The script users download and the compose file it starts in UI mode |
| `installer/` | Installer backend (Python, runs the playbooks), frontend (Vue) and the playbooks that call the collection. See [installer/README.md](installer/README.md) |
| `config-exporter/` | Image that reads the configuration of a running SLM and writes it into a local checkout of the core, for development. See the development environment documentation of the core |
| `tests/backend/` | System tests against an installed SLM (Maven, JUnit, REST Assured) |
| `tests/ui/` | Playwright tests of the UI |
| `build/` | Compose file and version (`build/.env`) for building the images |
| `.github/workflows/` | `build.yml` builds and pushes the images, `staging.yml` is the reusable workflow that installs a version on a staging VM and runs the system tests |

## Images

`ghcr.io/eclipse-slm/slm-installer/{installer-api, installer-ui, config-exporter}:<SLM version>`. The version is
`SLM_VERSION` in `build/.env`; the default of the script (`slm-installer.sh`), `installer/.env`
and `installer/backend/version.py` have to name the same version.

Pull requests build the images and compile the system tests without pushing; a merge to `main` (or a push to a
`release/*` branch) pushes the images.

## Release

The installer carries the SLM version; the release checklist of all repositories is
[RELEASE.md of eclipse-slm/slm](https://github.com/eclipse-slm/slm/blob/develop/RELEASE.md). For the installer:

- `build/set-slm-version.sh <version>` sets the version in all files (`X.Y.Z`, `X.Y.Z-rc.N` or `X.Y.Z-SNAPSHOT`); for a
  release or RC it also lets `slm-installer.sh` download its compose file from the tag of that version.
- A release is prepared on `release/X.Y.Z` (branched from `main`): set the version, pin the Ansible collection and all
  roles in `installer/ansible/requirements.yml` to their tags, push (the images are built for the branch), then tag
  `X.Y.Z-rc.N` or `X.Y.Z`. `main` keeps the next `-SNAPSHOT` version and the roles from `main`.

## Staging

The core calls `staging.yml` after it has built its images (see the comment at the top of the workflow). It installs the
given SLM version on the staging VM with the installer image of the same version and runs the system tests of this
repository, taken from `installer-ref` (default `main`), against it.

## System tests

```bash
cd tests
mvn test -pl backend -Dtest=ConsulTests,KeycloakTests,VaultTests
```

`./mvnw` instead of `mvn` uses the Maven version the build plugins need (3.9.x); the staging job runs the tests on the
VM with it, so the Maven installed there does not matter.

The tests expect an installed SLM; `TARGET_HOST` names the host (see `tests/backend/.../TestConfig.java`).

## History

The installer, the config-exporter and the tests were part of [eclipse-slm/slm](https://github.com/eclipse-slm/slm)
(`stack/installer`, `stack/src/installer`, `stack/src/config-exporter`, `stack/config-exporter`, `tests`) until they
moved into this repository, with their history. The images were `ghcr.io/eclipse-slm/slm/{installer-api, installer-ui,
config-exporter}`; the old packages stay as they are.

## License

Apache License 2.0, see [LICENSE](LICENSE).
