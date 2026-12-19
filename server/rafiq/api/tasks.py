"""/v1/tasks, /v1/agents, /v1/repos."""

from __future__ import annotations

from typing import Annotated

from fastapi import APIRouter, Depends, Query, Request, Response

from rafiq.agents import TaskService
from rafiq.auth.deps import current_device
from rafiq.contracts.models import (
    AgentInfo,
    Event,
    NewTaskRequest,
    RepoInfo,
    Task,
    TaskDiff,
    TaskState,
    TextRequest,
)
from rafiq.db import EventRepo, TaskRepo

router = APIRouter(prefix="/v1", dependencies=[Depends(current_device)])


def _tasks(request: Request) -> TaskService:
    return request.app.state.tasks


Tasks = Annotated[TaskService, Depends(_tasks)]


@router.get("/agents", response_model=list[AgentInfo])
async def list_agents(request: Request) -> list[AgentInfo]:
    return request.app.state.agents.list()


@router.get("/repos", response_model=list[RepoInfo])
async def list_repos(request: Request) -> list[RepoInfo]:
    return [RepoInfo(id=k, path=str(v)) for k, v in request.app.state.settings.repos.items()]


@router.get("/tasks", response_model=list[Task])
async def list_tasks(
    request: Request, state: TaskState | None = None, limit: Annotated[int, Query(ge=1, le=500)] = 100,
) -> list[Task]:
    async with request.app.state.db.session() as s:
        return await TaskRepo(s).list(state, limit)


@router.post("/tasks", response_model=Task)
async def create_task(body: NewTaskRequest, tasks: Tasks) -> Task:
    return await tasks.start(body)


@router.get("/tasks/{task_id}", response_model=Task)
async def get_task(task_id: str, tasks: Tasks) -> Task:
    return await tasks.get(task_id)


@router.get("/tasks/{task_id}/events", response_model=list[Event])
async def task_events(
    task_id: str, request: Request, tasks: Tasks, since: Annotated[int, Query(ge=0)] = 0,
) -> list[Event]:
    await tasks.get(task_id)
    async with request.app.state.db.session() as s:
        return await EventRepo(s).for_task(task_id, since)


@router.post("/tasks/{task_id}/messages", status_code=202)
async def send_message(task_id: str, body: TextRequest, tasks: Tasks) -> Response:
    await tasks.send(task_id, body.text)
    return Response(status_code=202)


@router.post("/tasks/{task_id}/cancel", response_model=Task)
async def cancel_task(task_id: str, tasks: Tasks) -> Task:
    return await tasks.cancel(task_id)


@router.post("/tasks/{task_id}/done", response_model=Task)
async def mark_done(task_id: str, tasks: Tasks) -> Task:
    return await tasks.mark_done(task_id)


@router.get("/tasks/{task_id}/diff", response_model=TaskDiff)
async def task_diff(task_id: str, tasks: Tasks) -> TaskDiff:
    return await tasks.diff(task_id)
