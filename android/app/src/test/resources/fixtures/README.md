# Server JSON Fixtures

Place JSON fixture files copied from the server repository in this directory.
`ContractFixturesTest` parses each present file against `app.rafiq.core.contracts`
and skips any file that has not been added yet.

Supported filenames:
- `task.json` (`Task`)
- `tasks.json` (`List<Task>`)
- `approval.json` (`Approval`)
- `approvals.json` (`List<Approval>`)
- `decision_request.json` (`DecisionRequest`)
- `chat_message.json` (`ChatMessage`)
- `chat_history.json` (`List<ChatMessage>`)
- `event.json` (`Event`)
- `events.json` (`List<Event>`)
- `task_diff.json` (`TaskDiff`)
- `agent_info.json` (`AgentInfo` or `List<AgentInfo>`)
- `repo_info.json` (`RepoInfo` or `List<RepoInfo>`)
- `device.json` (`Device` or `List<Device>`)
- `pair_request.json` (`PairRequest`)
- `pair_response.json` (`PairResponse`)
- `push_registration.json` (`PushRegistration`)
- `push_payload.json` (`PushPayload`)
- `new_task_request.json` (`NewTaskRequest`)
- `cost_day.json` (`CostDay` or `List<CostDay>`)
