"""Error envelope: every error response is {"error": {"code", "message"}} (contracts.md section 1).

Codes: unauthorized, not_found, conflict, expired, invalid, rate_limited.
"""

from __future__ import annotations

from typing import Literal

import structlog
from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException as StarletteHTTPException

ErrorCode = Literal["unauthorized", "not_found", "conflict", "expired", "invalid", "rate_limited"]

_STATUS_CODES: dict[int, ErrorCode] = {
    401: "unauthorized",
    403: "unauthorized",
    404: "not_found",
    409: "conflict",
    410: "expired",
    429: "rate_limited",
}

log = structlog.get_logger("rafiq.errors")


class ApiError(Exception):
    def __init__(self, status: int, code: ErrorCode, message: str) -> None:
        super().__init__(message)
        self.status = status
        self.code = code
        self.message = message


def unauthorized(message: str = "Missing, unknown or revoked device token.") -> ApiError:
    return ApiError(401, "unauthorized", message)


def not_found(message: str = "Not found.") -> ApiError:
    return ApiError(404, "not_found", message)


def invalid(message: str) -> ApiError:
    return ApiError(400, "invalid", message)


def conflict(message: str) -> ApiError:
    return ApiError(409, "conflict", message)


def expired(message: str) -> ApiError:
    return ApiError(410, "expired", message)


def error_body(code: str, message: str) -> dict:
    return {"error": {"code": code, "message": message}}


def _response(status: int, code: str, message: str) -> JSONResponse:
    headers = {"WWW-Authenticate": "Bearer"} if status == 401 else None
    return JSONResponse(error_body(code, message), status_code=status, headers=headers)


def install_error_handlers(app: FastAPI) -> None:
    @app.exception_handler(ApiError)
    async def _api_error(_req: Request, exc: ApiError) -> JSONResponse:
        # Expected errors: one warning with the reason the client sees, so a bare
        # "400" in the log can be traced. 401s are already logged as auth_failed.
        if exc.status != 401:
            log.warning("api_error", status=exc.status, code=exc.code, reason=exc.message)
        return _response(exc.status, exc.code, exc.message)

    @app.exception_handler(StarletteHTTPException)
    async def _http_error(_req: Request, exc: StarletteHTTPException) -> JSONResponse:
        code = _STATUS_CODES.get(exc.status_code, "invalid")
        message = exc.detail if isinstance(exc.detail, str) else "Request failed."
        if exc.status_code != 401:
            log.warning("api_error", status=exc.status_code, code=code, reason=message)
        return _response(exc.status_code, code, message)

    @app.exception_handler(RequestValidationError)
    async def _validation_error(_req: Request, exc: RequestValidationError) -> JSONResponse:
        first = exc.errors()[0] if exc.errors() else {}
        where = ".".join(str(p) for p in first.get("loc", ()) if p != "body")
        message = f"{where}: {first.get('msg', 'invalid value')}" if where else "Invalid request body."
        log.warning("api_error", status=422, code="invalid", reason=message)
        return _response(422, "invalid", message)

    @app.exception_handler(Exception)
    async def _unhandled(req: Request, exc: Exception) -> JSONResponse:
        request_id = getattr(req.state, "request_id", None)
        # RequestContextMiddleware has already exited when ServerErrorMiddleware calls this handler,
        # so pass the id explicitly as well as logging the stack trace.
        log.exception(
            "unhandled_error",
            request_id=request_id,
            method=req.method,
            path=req.url.path,
        )
        response = _response(500, "invalid", "Internal server error.")
        if request_id:
            response.headers["X-Request-Id"] = request_id
        return response
