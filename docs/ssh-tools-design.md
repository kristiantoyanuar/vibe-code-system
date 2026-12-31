# SSH tools: run commands on one remote server

Design, 2026-12-31. Build steps 1 to 3 are built (merged into `main`, awaits review); step 4 is not done.
Decisions marked **user** were agreed that day.

## Goal

An MCP client runs commands on one remote server over SSH: quick ones that answer at once, and long ones that are
started, followed and stopped later.

## Decisions (user)

1. One remote server. No tool takes a host and there is no `ssh_host_list`.
2. Tool names: `ssh_run`, `ssh_job_start`, `ssh_job_list`, `ssh_job_get`, `ssh_job_output`, `ssh_job_stop`.

## Shape

```
MCP client -> Rust MCP server -> main app (/api/ssh/...) -> ssh -> remote server
```

The main app runs the system `ssh` program and keeps the job records. The MCP server only calls its API, as for every
other tool.

A job runs **detached on the remote server** and writes to files there. A dropped connection, a box restart or an
upgrade does not stop it. `ssh_run` is the same job with a wait added, so there is one mechanism.

## Tools

| Tool | Inputs (* required) | Returns |
|---|---|---|
| `ssh_run` | `command`*, `cwd`, `wait_seconds` (30, at most 300), `max_seconds` | the job, and the last of its output |
| `ssh_job_start` | `command`*, `cwd`, `label`, `max_seconds` (3600, at most 86400) | the job |
| `ssh_job_list` | `state`, `limit` (20) | jobs, newest first |
| `ssh_job_get` | `job_id`* | the job |
| `ssh_job_output` | `job_id`*, `offset` or `tail_lines` (100), `wait_seconds` (0, at most 300) | text, `next_offset`, `more`, the job |
| `ssh_job_stop` | `job_id`*, `force` | the job |

A job is `job_id`, `label`, `command`, `cwd`, `state`, `exit_code`, `started_by`, `started_at`, `ended_at`.

- **State:** `running`, `done` (exit 0), `failed` (other exit), `stopped`, `timed_out`, `lost` (no exit code and no
  process, for example after the remote server restarted), `not_started` (the server never got it).
- **`ssh_run` that takes too long:** the command is not killed. The answer says `running` and gives the `job_id`.
  `max_seconds` is what ends a command.
- **Output:** standard output and error together, as written. One call returns at most 64 KiB. `offset` is in bytes:
  pass back `next_offset` to get only what is new. With `wait_seconds` the call returns as soon as there is new output
  or the job ends.
- **Stop:** ends the whole process group with TERM, then KILL after 10 seconds. `force` sends KILL at once.
- **Input:** there is none. A command that asks a question gets end of file, so use flags such as `-y`.
  Each job starts a new shell: a `cd` or variable does not carry to the next one.

## On the remote server

Needs Linux, `sh`, `setsid` and `base64`. Each job has a folder `~/.semcp-jobs/<job_id>/` holding the command, the
output, the process group and the exit code.

- The command is sent encoded, so no quoting can change it.
- A small wrapper runs it in its own process group, applies `max_seconds` with its own timer and writes the exit code.
- Before a stop or a state check, the process is matched to the job, so a reused process number is never killed.
- A start removes job folders that ended more than 7 days ago. Their records stay; their output is gone.

## Setting up the server

Files on the box, in `/etc/super-engineer/ssh` (`SSH_TOOL_DIR` names another folder):

| File | Holds |
|---|---|
| `server.env` | `SSH_HOST`, `SSH_USER`, and `SSH_PORT` if not 22 |
| `id_ed25519` | the private key, without a passphrase |
| `known_hosts` | the server's host key |

With no files, the tools answer "SSH is not set up". That is the default, and removing the key switches them off.
The host key must match (`StrictHostKeyChecking=yes`, no password prompts). Changes apply at the next call.

On a box installed with `install.sh`, as root:

```sh
cd /etc/super-engineer/ssh
printf 'SSH_HOST=server.example.com\nSSH_USER=deploy\n' > server.env
ssh-keygen -t ed25519 -N '' -C super-engineer -f id_ed25519    # add id_ed25519.pub to the user's authorized_keys
ssh-keyscan server.example.com > known_hosts                   # compare the fingerprint with the server's own
chown superengineer:superengineer id_ed25519 && chmod 600 id_ed25519
chmod 644 server.env known_hosts
```

With Docker, put the three files in `./ssh` (ignored by Git and by the image build), or set `SSH_TOOL_HOST_DIR`. The
app runs as user 65534 there: `chown 65534 ssh/id_ed25519`.

`openssh-client` is in the box image and installed by `native-install.sh`.

## Access and records

- Only `full` MCP access. None of the six tools is in the Rust server's `read` list, because output and commands can
  hold secrets.
- `/api/ssh/...` answers on the main port only, which nginx does not expose.
- Every command, `ssh_run` included, is a row in `adm_ssh_job` (new migration, `V25`), written **before** the server
  is contacted. Rows are never deleted. The MCP server passes the signed-in user name as `started_by`.
- Output is not stored on the box.

## Risks

- `/mcp` is public on installs with an address. A stolen `full` token then also gives a shell on the remote server.
  Use a remote user that is not root and has only the rights the work needs.
- Service code has all rights on the box, so it can read the key.
- Text in command output is data, but an AI client may be misled by it into running more commands.
- Output size is not limited on the remote server: a command that prints without end can fill its disk until
  `max_seconds`.

## Build steps

Review after each.

1. Main app: migration, the remote wrapper script, `/api/ssh/...`, and `SshCheck.java` with a stand-in for `ssh` that
   runs the script locally.
2. Rust server: the six tools in `reference/tools.json` and `src/tools.rs`, and passing the user name on.
3. Install: `openssh-client`, `SSH_TOOL_DIR`, the Docker mount, and how to set up a server.
4. One real run against the remote server, chosen by the user.

## Not in this version

More than one server, input to a running command, file transfer, an admin page for jobs or for the server settings,
limits on which commands may run.
