# hermes-webui native client contract

Shared by the SwiftUI and Compose apps. Panel/API coverage is the bar,
not pixel-perfect cloning of 400k+ lines of WebUI JS.

Auth is cookie + CSRF. No bearer token.

- `GET /api/auth/status` → `{auth_enabled, logged_in, password_auth_enabled}`
- `POST /api/auth/login` `{password}` then scrape CSRF from `GET /`
- Send `X-Hermes-CSRF-Token` on every POST / PATCH / DELETE

## Chat

- `GET /api/sessions` — list. Count field is `messages` (fallback `message_count`).
- `POST /api/session/new` → `{session_id}`
- `GET /api/session?session_id=&messages=1&resolve_model=0&msg_limit=80`
  - messages live at `session.messages` or top-level `messages`
  - `content` may be a string **or** a parts array (`[{text,content,value}, …]`) — flatten/join
  - huge sidecars auto-tail unless `full=1`
  - `_messages_truncated` / `todo_state` may be present
- `POST /api/chat/start` **requires** `session_id` + `message` (optional `model`, `model_provider`, `explicit_model_pick`, `attachments`). Send **both** `model` and `model_provider` (same as desktop). Grok/xAI ids use a version **dot** (`grok-4.6`); never send `grok-4-6`.
- `POST /api/chat/steer` `{session_id,text}` → `{accepted}` — mid-run user text. Do **not** treat this as a new user bubble; render a STEER card. Attachments cannot go on steer — queue them for the next turn.
- `GET /api/reasoning?model=&provider=` → `{reasoning_effort, supported_efforts, supports_thinking_toggle}`
- `POST /api/reasoning` `{effort, model?, provider?}` — same keys as desktop composer
- `GET /api/chat/stream?stream_id=` SSE event `token` `{text}`
  - reconnect with `replay=1&after_seq=&after_event_id=` — do **not** treat socket close as cancel
- `GET /api/chat/stream/status?stream_id=` → `{active}`
- `GET /api/session/status?session_id=` → `{active_stream_id, message_count, agent_running}`
- `GET /api/session/stream?session_id=&known_count=` — live `server_turn_started` / `session_updated`
- `GET /api/sessions/events` — sidebar `sessions_changed`
- `GET /api/chat/cancel?stream_id=` — **only** when the user taps Stop. Send the active stream id (from `/api/chat/start` or `active_stream_id`); there is no POST/`session_id` form.
  - 200 `{ok:true, cancelled:true}` → keep the turn busy until the stream's terminal `cancel` event (or `/api/chat/stream/status` → inactive)
  - 200 `{ok:true, cancelled:false}` → no active stream; settle locally
  - non-2xx (e.g. 502 `{ok:false, error:"Gateway stop failed"}`) → the run may still be going: keep busy, show the error, let Stop be retried
- Leaving the app must not call cancel. Android holds a dataSync foreground service while a turn is live. iOS uses a background task + reconnect on resume.
- `POST /api/session/delete` `{session_id}`
- `POST /api/session/update` `{session_id, model?}`
- Never auto-send a test message.

## Approvals / clarify

- `GET /api/approval/pending?session_id=` → `{pending, pending_count}`
- `POST /api/approval/respond` `{session_id, approval_id, choice}`
  - choice: `once` | `session` | `always` | `deny`
- `GET /api/clarify/pending?session_id=`
- `POST /api/clarify/respond` `{session_id, clarify_id, response}`

## Other endpoints both apps use

- `GET /api/models` — composer model list
- `GET /api/prompts` — saved prompt chips
- `GET /api/skills/content?name=` — skill body
- `GET /api/crons/output?job_id=` — last cron output
- `GET /api/transcribe/capability` → `{available}`
- `POST /api/upload` multipart `session_id` + `file` → `{path,filename,mime,is_image}`

## Panels (same rail as desktop)

| Panel | GET | writes |
|---|---|---|
| Tasks | `/api/crons` `{jobs}` | `/api/crons/{run,pause,resume}` `{job_id}` |
| Kanban | `/api/kanban/board` `{columns:[{name,tasks}]}` | PATCH `/api/kanban/tasks/<id>` `{status}` |
| Skills | `/api/skills` `{skills:[{name,description,category,disabled}]}` | `/api/skills/toggle` `{name,enabled}` |
| Memory | `/api/memory` `{memory,user,soul,project_context}` | `/api/memory/write` `{section,content}` |
| Spaces | `/api/workspaces` `{workspaces,last}` | `/api/workspaces/add` `{path}`, `/api/workspaces/remove` `{path}` |
| Profiles | `/api/profiles` `{profiles,active}` | `/api/profile/switch` `{name}`, `/api/profile/create` `{name}`, `/api/profile/delete` `{name}` |
| Todos | from session `todo_state` / last tool `{todos}` | — |
| Insights | WebUI `GET /api/insights?days=` + `GET /api/skills/usage`. Period 7/30/90/365. **Not** `:8790`. | — |
| Console (Settings → System) | Hermes Console `GET :8790/api/usage` + `GET/POST :8790/api/cost-config` | — |
| Sessions extras | `GET /api/projects`; pin/archive/rename/duplicate/move/clear/share | `/api/session/{pin,archive,rename,duplicate,move,clear,delete}`, `/api/share/{create,revoke}`, `/api/projects/{create,delete,rename}` |
| Session export/import | `GET /api/session/export?session_id=` (JSON) `&format=html`; Markdown is client transcript | `POST /api/session/import` (JSON body), `POST /api/session/branch` `{session_id}` |
| Session search | `GET /api/sessions/search?q=` | — |
| Cron extras | `GET /api/crons/history?job_id=` `{runs}`, `GET /api/crons/status` `{running}` | `POST /api/crons/update` `{job_id,schedule,name,prompt,deliver}` |
| MCP | `GET /api/mcp/servers` `{servers}` | — |
| Personalities | `GET /api/personalities` | `POST /api/personality/set` `{session_id,name}` ('' clears) |
| Models extras | `GET /api/model/auxiliary` `{tasks}` | `POST /api/model/set` `{scope:"main",provider,model,advanced:{}}`, `POST /api/models/refresh` `{provider}`, `POST /api/providers/delete` `{provider}` |
| Extensions | `GET /api/extensions/registry` `{entries}` | `POST /api/extensions/{toggle,install,uninstall}` |
| Compression | `GET /api/session/compress/status?session_id=` | `POST /api/session/compress/start` `{session_id}` then poll status until done/error |
| Workspaces extras | `GET /api/workspaces/suggest?prefix=` | `POST /api/workspaces/reorder` `{paths}` |
| Health | `GET /api/system/health`, `GET /api/health/agent`, `GET /api/gateway/status` | — |
| Kanban extras | boards list | `POST /api/kanban/boards` `{slug,name,switch}`, `POST /api/kanban/tasks/bulk` `{ids,status}` |
| Files | `/api/list?session_id=&path=` `{entries,workspace}` | `/api/file/save`, `/api/file/create` `{path,content}`, `/api/file/create-dir`, `/api/file/delete` `{path,recursive}`, `/api/file/rename` `{path,new_name}`, `/api/file/move` `{path,dest_dir}` |
| Slash commands | `GET /api/commands` | `POST /api/commands/exec` `{command}`; retry/undo/yolo/title also have dedicated session endpoints |
| Session turn extras | — | `/api/session/retry`, `/api/session/undo`, `/api/session/title/regenerate`, `GET/POST /api/session/yolo` |
| Auth | `/api/auth/status`, `/api/auth/login` | `POST /api/auth/logout` |
| Updates | `POST /api/updates/check` `{force}` | `POST /api/updates/apply` `{target}` |
| Terminal | SSE `/api/terminal/output?session_id=` event `output` `{text}` | `/api/terminal/{start,input,close}` |
| Logs | `/api/logs?file=agent&tail=200` `{lines}` | — |
| Settings | `/api/settings` grouped as Conversation / Appearance / Preferences / System; `/api/providers`; `/api/plugins`; `/api/extensions/status` | `POST /api/settings`, `POST /api/providers` `{provider,api_key}` |

## Files / terminal / voice

- List: `GET /api/list?session_id=&path=`
- Read: `GET /api/file?session_id=&path=` → `{path,content,size,lines}`
- Save: `POST /api/file/save` `{session_id,path,content}`
- Terminal start: `POST /api/terminal/start` `{session_id,rows,cols}`
- Terminal input: `POST /api/terminal/input` `{session_id,data}`
- Terminal stream: `GET /api/terminal/output?session_id=` SSE `output` `{text}`
- Dictate: `POST /api/transcribe` multipart `file` → `{transcript}`
- Speak: `POST /api/tts` `{text,engine}` → audio bytes

## Honest gaps

Mermaid is a **native subset** (flowchart / sequence / pie) drawn on Canvas —
not mermaid.js. Terminal strips ANSI. Voice uses the server STT/TTS endpoints
plus the device mic; it is not browser SpeechRecognition. No WebView.
Transcript markdown (bold/links/code) and image thumbnails are not rendered;
attachments show as name chips.
