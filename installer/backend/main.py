from __future__ import annotations

import asyncio
import ipaddress
import os
import re
import shutil
import subprocess
import threading
from contextlib import suppress
from datetime import datetime, timezone
from enum import StrEnum
from pathlib import Path
from typing import Any, Callable, Dict, Optional

import yaml
from fastapi import APIRouter, FastAPI, HTTPException, WebSocket, WebSocketDisconnect
from pydantic import BaseModel, ConfigDict, Field
from starlette.websockets import WebSocketState

from backend.features import (
    LOOPBACK_PATTERN,
    InvalidSelection,
    Resolved,
    Selection,
    describe_catalog,
    load_catalog,
    resolve,
    write_env_directory,
)
from backend.job_manager import TERMINAL_STATUSES, JobManager
from backend.local_ui import LocalUiMiddleware
from backend.runner import PlaybookRunOptions, create_runner
from backend.version import slm_version

API_PREFIX = "/api"

app = FastAPI(
    title="SLM Installer API",
    version="1.0.0",
    docs_url=f"{API_PREFIX}/docs",
    redoc_url=f"{API_PREFIX}/redoc",
    openapi_url=f"{API_PREFIX}/openapi.json",
)
app.add_middleware(LocalUiMiddleware)

job_manager = JobManager()
FIXED_SLM_VERSION = slm_version()
INSTALLER_COMPOSE_PROJECT_NAME = "eclipse-slm-installer"
# Compose project of the installed SLM (ENV.COMPOSE_PROJECT_NAME in the eclipse.slm collection)
SLM_COMPOSE_PROJECT_NAME = "eclipse-slm"
api_router = APIRouter(prefix=API_PREFIX)


class LogLevelName(StrEnum):
    STANDARD = "standard"
    DETAILED = "detailed"
    DEBUG = "debug"
    TRACE = "trace"


LOG_LEVEL_TO_VERBOSITY = {
    LogLevelName.STANDARD: 1,
    LogLevelName.DETAILED: 2,
    LogLevelName.DEBUG: 3,
    LogLevelName.TRACE: 4,
}
STREAM_POLL_INTERVAL_SECONDS = 1.0
app.state.shutdown_requested = False
# Keycloak password the installer generated: handed out once after the installation, never stored in the job
app.state.generated_keycloak_password = ""
FEATURES = load_catalog()


class JobOptionsRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    logLevel: LogLevelName = LogLevelName.STANDARD


class JobCreateRequest(JobOptionsRequest):
    slmHostname: str = Field(min_length=1)
    slmIp: str = Field(min_length=1)
    # What the UI lets a person choose; without it the defaults of the playbooks apply
    selection: Optional[Selection] = None


class UninstallRequest(JobOptionsRequest):
    pass


class JobResponse(BaseModel):

    operation: str
    status: str
    startTime: Optional[str]
    endTime: Optional[str]
    exitCode: Optional[int]
    cancelRequested: bool


class JobLogsResponse(BaseModel):
    logs: list[Dict[str, Any]]


class InstallDefaultsResponse(BaseModel):
    slmHostname: str
    slmIp: str
    version: str
    installDirectory: str


class GeneratedPasswordResponse(BaseModel):
    keycloakPassword: str


class InstallationResponse(BaseModel):
    installed: bool
    containers: int
    volumes: int
    slmHostname: str = ""
    slmVersion: str = ""
    # The generated password of the Keycloak administration was not fetched yet
    generatedPasswordAvailable: bool = False


class InstallerStopResponse(BaseModel):
    status: str
    message: str


def _record_to_response(record: Dict[str, Any]) -> JobResponse:
    return JobResponse(
        operation=record["operation"],
        status=record["status"],
        startTime=record["startTime"],
        endTime=record["endTime"],
        exitCode=record["exitCode"],
        cancelRequested=record["cancelRequested"],
    )


def _idle_response() -> JobResponse:
    return JobResponse(
        operation="none",
        status="idle",
        startTime=None,
        endTime=None,
        exitCode=None,
        cancelRequested=False,
    )

def _verbosity_for_log_level(log_level: LogLevelName) -> int:
    return LOG_LEVEL_TO_VERBOSITY[log_level]


def _raise_if_active_job_exists() -> None:
    if job_manager.get_active_job() is not None:
        raise HTTPException(status_code=409, detail="Another install or uninstall job is already running")


def _slm_compose_project_name() -> str:
    return os.getenv("SLM_COMPOSE_PROJECT_NAME", SLM_COMPOSE_PROJECT_NAME)


def _count_docker_objects(kind: str, project_name: str) -> int:
    command = ["docker", kind, "ls", "-q", "--filter", f"label=com.docker.compose.project={project_name}"]
    if kind == "container":
        command.insert(3, "-a")
    result = subprocess.run(command, capture_output=True, text=True, check=False)
    if result.returncode != 0:
        raise RuntimeError(f"docker {kind} ls failed: {result.stderr.strip()}")
    return len([line for line in result.stdout.splitlines() if line.strip()])


def _install_directory() -> str:
    return os.getenv("INSTALL_DIRECTORY", "/opt/eclipse-slm")


def _installed_address() -> Dict[str, str]:
    """Host name and version the installation recorded in env.yml; the rest of the file is secret and stays here."""
    try:
        recorded = yaml.safe_load((Path(_install_directory()) / "env.yml").read_text(encoding="utf-8"))
    except (OSError, yaml.YAMLError):
        return {}
    if not isinstance(recorded, dict):
        return {}
    return {
        "slmHostname": str(recorded.get("SLM_HOSTNAME") or ""),
        "slmVersion": str(recorded.get("SLM_VERSION") or ""),
    }


def _last_install_succeeded() -> bool:
    record = job_manager.get_latest_job()
    return bool(record and record.operation == "install" and record.status == "successful")


def _existing_installation() -> InstallationResponse:
    """An SLM installation exists as long as containers or volumes of its compose project are left.

    A second install over it fails (e.g. RabbitMQ keeps the credentials of the first run in its volume), so
    it has to be uninstalled first. The job history of the API is not enough: it is lost when the installer
    restarts, and a failed install leaves containers and volumes behind as well.
    """
    project_name = _slm_compose_project_name()
    containers = _count_docker_objects("container", project_name)
    volumes = _count_docker_objects("volume", project_name)
    return InstallationResponse(
        installed=containers > 0 or volumes > 0,
        containers=containers,
        volumes=volumes,
        generatedPasswordAvailable=_last_install_succeeded() and bool(app.state.generated_keycloak_password),
        **_installed_address(),
    )


def _raise_if_installation_exists() -> None:
    try:
        installation = _existing_installation()
    except (OSError, RuntimeError) as exc:
        raise HTTPException(status_code=500, detail=f"Could not check for an existing installation: {exc}") from exc
    if installation.installed:
        raise HTTPException(
            status_code=409,
            detail=(
                f"SLM is already installed (compose project '{_slm_compose_project_name()}': "
                f"{installation.containers} containers, {installation.volumes} volumes). Uninstall it first."
            ),
        )


@app.on_event("startup")
async def on_startup() -> None:
    app.state.shutdown_requested = False


@app.on_event("shutdown")
async def on_shutdown() -> None:
    app.state.shutdown_requested = True
    await job_manager.shutdown()


def _utc_timestamp() -> str:
    # datetime.utcnow() is deprecated since Python 3.12; keep the "...Z" format of the events
    return datetime.now(timezone.utc).replace(tzinfo=None).isoformat() + "Z"


async def _append_queued_event(job_id: str, operation: str) -> None:
    action = "installation" if operation == "install" else "uninstallation"
    await job_manager.append_event(
        job_id,
        {
            "jobId": job_id,
            "type": "status",
            "timestamp": _utc_timestamp(),
            "level": "info",
            "message": f"Job queued for {action}",
            "raw": {"oldStatus": None, "newStatus": "queued", "exitCode": None, "operation": operation},
        },
    )


def _start_background_job(
    record: Any,
    runner: Any,
    options: Any,
    failure_message: str,
    on_finished: Optional[Callable[[], None]] = None,
) -> None:
    event_loop = asyncio.get_running_loop()

    def log_event_to_container(event: Dict[str, Any]) -> None:
        message = str(event.get("message", "")).strip()
        if not message:
            return
        print(message, flush=True)

    def submit(coro: Any, wait: bool = False) -> None:
        if event_loop.is_closed() or app.state.shutdown_requested:
            return

        try:
            future = job_manager.submit_coro_from_thread(coro, event_loop)
        except RuntimeError:
            return

        if wait:
            with suppress(Exception):
                future.result(timeout=5)

    def emit(event: Dict[str, Any]) -> None:
        log_event_to_container(event)
        submit(job_manager.append_event(record.job_id, event))

    def run_job() -> None:
        try:
            current = job_manager.get_job(record.job_id)
            if current and current.status == "canceled":
                return

            if job_manager.is_cancel_requested(record.job_id):
                submit(job_manager.mark_canceled(record.job_id), wait=True)
                return

            submit(job_manager.mark_running(record.job_id), wait=True)
            exit_code = runner.run(
                options,
                emit=emit,
                on_process_started=lambda handle: job_manager.register_execution_handle(record.job_id, handle),
            )

            if job_manager.is_cancel_requested(record.job_id):
                submit(job_manager.mark_canceled(record.job_id, exit_code))
            else:
                submit(job_manager.mark_finished(record.job_id, exit_code))
        except Exception as exc:
            emit(
                {
                    "jobId": record.job_id,
                    "type": "error",
                    "timestamp": _utc_timestamp(),
                    "level": "error",
                    "message": f"{failure_message}: {exc}",
                    "raw": {"exception": str(exc), "operation": record.operation},
                }
            )
            if job_manager.is_cancel_requested(record.job_id):
                submit(job_manager.mark_canceled(record.job_id, exit_code=1))
            else:
                submit(job_manager.mark_failed_to_start(record.job_id))
        finally:
            job_manager.clear_execution_handle(record.job_id)
            if on_finished is not None:
                on_finished()

    threading.Thread(target=run_job, daemon=True).start()


def _stop_installer_stack(project_name: str) -> None:
    """Stop and remove all containers that belong to the installer compose project."""
    ids_cmd = [
        "docker",
        "ps",
        "-aq",
        "--filter",
        f"label=com.docker.compose.project={project_name}",
    ]
    ids_result = subprocess.run(ids_cmd, capture_output=True, text=True, check=False)
    ids = [container_id.strip() for container_id in ids_result.stdout.splitlines() if container_id.strip()]
    if not ids:
        return

    subprocess.run(["docker", "rm", "-f", *ids], capture_output=True, text=True, check=False)


def _docker_host_gateway_ip() -> str:
    """Return the Docker host gateway IP as seen from inside this container."""
    route_path = "/proc/net/route"
    try:
        with open(route_path, "r", encoding="utf-8") as handle:
            lines = handle.readlines()
    except OSError as exc:
        raise RuntimeError(f"Could not read {route_path}: {exc}") from exc

    for line in lines[1:]:
        parts = line.split()
        if len(parts) < 3:
            continue
        destination = parts[1]
        gateway_hex = parts[2]
        if destination != "00000000":
            continue

        try:
            gateway_int = int(gateway_hex, 16)
            gateway_bytes = gateway_int.to_bytes(4, byteorder="little", signed=False)
            return str(ipaddress.IPv4Address(gateway_bytes))
        except (ValueError, OverflowError):
            continue

    raise RuntimeError("Could not determine Docker host gateway IP from /proc/net/route")


def _ensure_container_hostname_mapping(hostname: str) -> None:
    hostname = hostname.strip()
    if not hostname:
        return

    ip_address = _docker_host_gateway_ip()

    hosts_path = "/etc/hosts"
    try:
        with open(hosts_path, "r", encoding="utf-8") as handle:
            lines = handle.readlines()
    except OSError as exc:
        raise RuntimeError(f"Could not read {hosts_path}: {exc}") from exc

    rewritten: list[str] = []
    for line in lines:
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            rewritten.append(line)
            continue

        parts = stripped.split()
        aliases = parts[1:]
        if hostname in aliases:
            continue
        rewritten.append(line)

    rewritten.append(f"{ip_address}\t{hostname}\n")

    try:
        with open(hosts_path, "w", encoding="utf-8") as handle:
            handle.writelines(rewritten)
    except OSError as exc:
        raise RuntimeError(f"Could not write {hosts_path}: {exc}") from exc


@api_router.post("/install", response_model=JobResponse, status_code=201)
async def start_install(request: JobCreateRequest) -> JobResponse:
    _raise_if_active_job_exists()
    _raise_if_installation_exists()
    if re.match(LOOPBACK_PATTERN, request.slmHostname.strip().lower()):
        raise HTTPException(
            status_code=422,
            detail={"slmHostname": "Enter a name or address that other computers can reach, not localhost."},
        )
    try:
        resolved = resolve(FEATURES, request.selection) if request.selection else Resolved()
    except InvalidSelection as exc:
        raise HTTPException(status_code=422, detail=exc.errors) from exc

    try:
        _ensure_container_hostname_mapping(request.slmHostname)
    except RuntimeError as exc:
        raise HTTPException(status_code=500, detail=str(exc)) from exc

    env_directory = ""
    if request.selection:
        try:
            env_directory = write_env_directory(resolved.vars)
        except (OSError, yaml.YAMLError) as exc:
            raise HTTPException(status_code=500, detail=f"Could not write the settings: {exc}") from exc
    app.state.generated_keycloak_password = resolved.generatedKeycloakPassword

    # Without the settings: they contain passwords
    request_data = request.model_dump(exclude={"selection"})
    record = job_manager.create_job(request_data, operation="install")
    await _append_queued_event(record.job_id, operation="install")

    runner = create_runner()
    options = PlaybookRunOptions(
        job_id=record.job_id,
        playbook_path=os.getenv("INSTALLER_PLAYBOOK", "main.yml"),
        working_dir=os.getenv("INSTALLER_WORKING_DIR", "/ansible/installer/src"),
        env_file=os.getenv("INSTALLER_ENV_FILE", "/env/env.yml"),
        verbosity=_verbosity_for_log_level(request.logLevel),
        execution_env={
            "SLM_HOSTNAME": request.slmHostname,
            "SLM_IP": request.slmIp,
            "SLM_VERSION": FIXED_SLM_VERSION,
            **resolved.env,
            **({"ENV_DIRECTORY": env_directory} if env_directory else {}),
        },
    )
    _start_background_job(
        record,
        runner,
        options,
        failure_message="Installer execution failed",
        on_finished=(lambda: shutil.rmtree(env_directory, ignore_errors=True)) if env_directory else None,
    )

    latest = job_manager.get_job(record.job_id)
    return _record_to_response(latest.to_dict())


@api_router.post("/uninstall", response_model=JobResponse, status_code=201)
async def start_uninstall(request: UninstallRequest) -> JobResponse:
    _raise_if_active_job_exists()

    request_data = request.model_dump()
    record = job_manager.create_job(request_data, operation="uninstall")
    await _append_queued_event(record.job_id, operation="uninstall")

    runner = create_runner()
    options = PlaybookRunOptions(
        job_id=record.job_id,
        playbook_path=os.getenv("INSTALLER_UNINSTALL_PLAYBOOK", "main.yml"),
        working_dir=os.getenv("INSTALLER_UNINSTALL_WORKING_DIR", "/ansible/uninstaller/src"),
        env_file=os.getenv("INSTALLER_ENV_FILE", "/env/env.yml"),
        verbosity=_verbosity_for_log_level(request.logLevel),
        execution_env={
            "SLM_VERSION": FIXED_SLM_VERSION,
        },
    )
    _start_background_job(record, runner, options, failure_message="Uninstaller playbook execution failed")

    latest = job_manager.get_job(record.job_id)
    return _record_to_response(latest.to_dict())


@api_router.get("/defaults", response_model=InstallDefaultsResponse)
async def get_defaults() -> InstallDefaultsResponse:
    """Values the installer was started with (slm-installer.sh / docker-compose.yml), to prefill the form."""
    return InstallDefaultsResponse(
        slmHostname=os.getenv("SLM_HOSTNAME", "").strip(),
        slmIp=os.getenv("SLM_IP", "").strip(),
        version=os.getenv("INSTALLER_DISPLAY_VERSION", "").strip() or FIXED_SLM_VERSION,
        installDirectory=_install_directory(),
    )


@api_router.get("/features")
async def get_features() -> Dict[str, Any]:
    """Features and settings to choose from; secrets the installer was started with are only marked as provided."""
    return describe_catalog(FEATURES)


@api_router.post("/generated-password", response_model=GeneratedPasswordResponse)
async def take_generated_password() -> GeneratedPasswordResponse:
    """The generated password of the Keycloak administration, once, after a successful installation."""
    if not _last_install_succeeded():
        raise HTTPException(status_code=409, detail="No finished installation")
    password, app.state.generated_keycloak_password = app.state.generated_keycloak_password, ""
    return GeneratedPasswordResponse(keycloakPassword=password)


@api_router.get("/installation", response_model=InstallationResponse)
async def get_installation() -> InstallationResponse:
    """Whether an SLM installation exists on the Docker host; the UI only offers "Install" when there is none."""
    try:
        return _existing_installation()
    except (OSError, RuntimeError) as exc:
        raise HTTPException(status_code=500, detail=f"Could not check for an existing installation: {exc}") from exc


# The latest job, also when it has finished: after a reload the UI still shows its result and log
@api_router.get("/job", response_model=JobResponse)
async def get_job() -> JobResponse:
    record = job_manager.get_latest_job()
    if not record:
        return _idle_response()
    return _record_to_response(record.to_dict())


@api_router.get("/logs", response_model=JobLogsResponse)
async def get_job_logs() -> JobLogsResponse:
    record = job_manager.get_latest_job()
    if not record:
        return JobLogsResponse(logs=[])
    return JobLogsResponse(logs=record.logs)


@api_router.post("/cancel", response_model=JobResponse)
async def cancel_job() -> JobResponse:
    record = job_manager.get_active_job()
    if not record:
        raise HTTPException(status_code=409, detail="No active job to cancel")

    updated = await job_manager.request_cancel(record.job_id)
    if not updated:
        raise HTTPException(status_code=409, detail="No active job to cancel")

    return _record_to_response(updated.to_dict())


@api_router.post("/installer/stop", response_model=InstallerStopResponse, status_code=202)
async def stop_installer() -> InstallerStopResponse:
    project_name = os.getenv("INSTALLER_COMPOSE_PROJECT_NAME", INSTALLER_COMPOSE_PROJECT_NAME)
    threading.Thread(target=_stop_installer_stack, args=(project_name,), daemon=True).start()
    return InstallerStopResponse(
        status="stopping",
        message=f"Stopping installer stack '{project_name}'.",
    )


def _is_terminal_status_event(event: Dict[str, Any]) -> bool:
    return event.get("type") == "status" and event.get("raw", {}).get("newStatus") in TERMINAL_STATUSES


@api_router.websocket("/stream")
async def stream_job(websocket: WebSocket) -> None:
    # The latest job, not only an active one: a job that ended before the client connected still
    # delivers its log and final status
    record = job_manager.get_latest_job()
    if not record:
        await websocket.close(code=4404, reason="Job not found")
        return

    job_id = record.job_id

    await websocket.accept()

    # Subscribe before taking the snapshot, so that no event falls between replay and live stream;
    # events that are in both are sent once
    queue = await job_manager.subscribe(job_id)
    replayed = list(record.logs)
    replayed_ids = {id(event) for event in replayed}
    try:
        for event in replayed:
            await websocket.send_json(event)

        # The job had already ended: its final status was part of the replay
        finished = any(_is_terminal_status_event(event) for event in replayed)

        while not finished:
            if app.state.shutdown_requested:
                break

            try:
                event = await asyncio.wait_for(queue.get(), timeout=STREAM_POLL_INTERVAL_SECONDS)
            except asyncio.TimeoutError:
                continue

            if event is None:
                break

            if id(event) in replayed_ids:
                continue

            await websocket.send_json(event)
            if _is_terminal_status_event(event):
                break
    except WebSocketDisconnect:
        await job_manager.unsubscribe(job_id, queue)
    except asyncio.CancelledError:
        await job_manager.unsubscribe(job_id, queue)
        raise
    except Exception:
        await job_manager.unsubscribe(job_id, queue)
        if websocket.application_state == WebSocketState.CONNECTED:
            with suppress(RuntimeError):
                await websocket.close(code=1011, reason="Stream failed")
    else:
        await job_manager.unsubscribe(job_id, queue)
        if websocket.application_state == WebSocketState.CONNECTED:
            with suppress(RuntimeError):
                await websocket.close(code=1000)


app.include_router(api_router)


