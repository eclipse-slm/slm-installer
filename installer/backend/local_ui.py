"""Accept only requests of the installer UI itself.

The installer API has no authentication. A browser on the installer host would also send it requests of other web
pages, so the Host header has to be a known name of the installer and the Origin has to be the installer UI.
"""

from __future__ import annotations

import ipaddress
import os
from urllib.parse import urlsplit

from starlette.datastructures import Headers
from starlette.responses import JSONResponse
from starlette.types import ASGIApp, Receive, Scope, Send

ALLOWED_HOSTS_ENV = "INSTALLER_UI_ALLOWED_HOSTS"


def _hostname(netloc: str) -> str:
    try:
        return (urlsplit(f"//{netloc}").hostname or "").lower()
    except ValueError:
        return ""


def _is_known_host(hostname: str) -> bool:
    if hostname == "localhost":
        return True
    try:
        ipaddress.ip_address(hostname)
        return True
    except ValueError:
        pass
    configured = [os.getenv("SLM_HOSTNAME", ""), *os.getenv(ALLOWED_HOSTS_ENV, "").split(",")]
    return hostname != "" and hostname in {name.strip().lower() for name in configured}


def is_request_of_installer_ui(headers: Headers) -> bool:
    host = headers.get("host", "")
    if not _is_known_host(_hostname(host)):
        return False
    origin = headers.get("origin")
    if origin is None:
        return headers.get("sec-fetch-site", "none") in ("none", "same-origin")
    try:
        parsed = urlsplit(origin)
    except ValueError:
        return False
    return parsed.scheme in ("http", "https") and parsed.netloc.lower() == host.lower()


class LocalUiMiddleware:
    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] in ("http", "websocket") and not is_request_of_installer_ui(Headers(scope=scope)):
            if scope["type"] == "websocket":
                await receive()
                await send({"type": "websocket.close", "code": 1008, "reason": "Not a request of the installer UI"})
                return
            response = JSONResponse(
                {
                    "detail": "Not a request of the installer UI. Open it via localhost, an IP address or the SLM "
                    f"hostname, or add its host name to {ALLOWED_HOSTS_ENV}."
                },
                status_code=403,
            )
            await response(scope, receive, send)
            return
        await self.app(scope, receive, send)
