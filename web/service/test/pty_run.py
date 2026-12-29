#!/usr/bin/env python3
"""Runs a command on a pseudo terminal and answers its prompts, so the interactive scripts can be tested.
Input: one JSON argument {"argv": [...], "env": {...}, "cwd": "...", "steps": [[regex, reply], ...]}.
Each step waits for its regex in the output, then (after a short pause, so a hidden prompt has switched echo off) types the reply.
Output: one JSON line {"code": <exit code>, "out": "<everything printed>"}."""
import json, os, pty, re, select, sys, time

cfg = json.loads(sys.argv[1])
pid, fd = pty.fork()
if pid == 0:
    os.chdir(cfg.get("cwd", "."))
    os.execvpe(cfg["argv"][0], cfg["argv"], cfg["env"])

out = ""
mark = 0  # prompts are looked for after the previous reply only
deadline = time.time() + cfg.get("timeout", 60)


def pump(wait=0.2):
    global out
    ready, _, _ = select.select([fd], [], [], wait)
    if not ready:
        return True
    try:
        data = os.read(fd, 4096)
    except OSError:
        return False
    if not data:
        return False
    out += data.decode("utf-8", "replace")
    return True


alive = True
for pattern, reply in cfg["steps"]:
    while alive and not re.search(pattern, out[mark:]):
        if time.time() > deadline:
            break
        alive = pump()
    if not re.search(pattern, out[mark:]):
        break
    mark = len(out)
    time.sleep(0.25)
    os.write(fd, (reply + "\n").encode())
while alive and time.time() < deadline:
    alive = pump()
if alive:  # out of time: the command is stuck
    os.kill(pid, 9)
_, status = os.waitpid(pid, 0)
code = os.waitstatus_to_exitcode(status)
print(json.dumps({"code": code, "out": out}))
