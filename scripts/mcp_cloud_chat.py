#!/usr/bin/env python3
"""Chat with a cloud or local AI that can use the MCP server of the running desktop app.

The MCP server only listens on this computer, so a cloud model cannot reach it by itself. This script sits in between:
it gives the model the app's tool list, runs the tools the model asks for, and sends the results back.

    python3 scripts/mcp_cloud_chat.py groq
    python3 scripts/mcp_cloud_chat.py gemini --model <id>
    python3 scripts/mcp_cloud_chat.py openrouter --read-only
    python3 scripts/mcp_cloud_chat.py llama              (a llama-server on this computer, port 8080; needs no key)

Keys are asked for (hidden) and never saved. Or set them first: GROQ_API_KEY, OPENROUTER_API_KEY, NVIDIA_API_KEY,
GEMINI_API_KEY, and MCP_TOKEN for the app's token (Settings > AI (MCP)).

What the tools return (clip names, caption text, ...) is sent to the provider you pick; with "llama" it stays here.
"""
import argparse
import getpass
import json
import os
import sys
import time
import urllib.error
import urllib.request

PROVIDERS = {  # name: (base URL, key variable, default model or None = choose from the provider's list)
    "groq": ("https://api.groq.com/openai/v1", "GROQ_API_KEY", "openai/gpt-oss-120b"),
    "openrouter": ("https://openrouter.ai/api/v1", "OPENROUTER_API_KEY", "openrouter/free"),
    "nvidia": ("https://integrate.api.nvidia.com/v1", "NVIDIA_API_KEY", None),
    "gemini": ("https://generativelanguage.googleapis.com/v1beta/openai", "GEMINI_API_KEY", None),
    "llama": ("http://127.0.0.1:8080/v1", "LLAMA_API_KEY", None),
}
MAX_STEPS = 15          # model calls per question, so a confused model cannot use up the daily limit
MAX_WAIT = 65           # longest rate-limit wait, in seconds
MAX_RESULT = 12_000     # characters of one tool result sent to the model

LOCAL = urllib.request.build_opener(urllib.request.ProxyHandler({}))    # never send the app's token through a proxy


class Failed(Exception):
    pass


def secret(variable, label):
    value = os.environ.get(variable) or getpass.getpass(label + " (hidden): ")
    value = value.strip()
    if not value:
        raise Failed(label + " is empty.")
    return value


class Mcp:
    def __init__(self, url, token, client):
        self.url, self.token, self.session, self.next_id = url, token, None, 0
        print("Connecting to the app. If it asks, allow \"" + client + "\".")
        started = self.rpc("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                                          "clientInfo": {"name": client, "version": "1.0"}})
        self.instructions = started.get("instructions", "")
        self.send({"jsonrpc": "2.0", "method": "notifications/initialized"})

    def send(self, message):
        headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream",
                   "Authorization": "Bearer " + self.token}
        if self.session:
            headers["Mcp-Session-Id"] = self.session
        request = urllib.request.Request(self.url, json.dumps(message).encode(), headers)
        try:
            with LOCAL.open(request, timeout=150) as response:     # the app waits up to 120 s for the user's answer
                self.session = response.headers.get("Mcp-Session-Id") or self.session
                body = response.read()
                return json.loads(body) if body else {}
        except urllib.error.HTTPError as e:
            text = e.read().decode(errors="replace")
            try:
                text = json.loads(text)["error"]["message"]
            except (ValueError, KeyError, TypeError):
                pass
            raise Failed("The app answered %d: %s" % (e.code, text))
        except OSError as e:
            raise Failed("Cannot reach the app at %s (%s). Is it open, with AI (MCP) on in Settings?" % (self.url, e))

    def rpc(self, method, params=None):
        self.next_id += 1
        answer = self.send({"jsonrpc": "2.0", "id": self.next_id, "method": method, "params": params or {}})
        if "error" in answer:
            raise Failed("The app: " + answer["error"].get("message", "error"))
        return answer.get("result", {})

    def call(self, name, arguments):
        result = self.rpc("tools/call", {"name": name, "arguments": arguments})
        parts = [p["text"] if p.get("type") == "text" else "(a picture, which this script does not pass on)"
                 for p in result.get("content", [])]
        return "\n".join(parts), bool(result.get("isError"))


class Model:
    def __init__(self, base, key, model=None):
        self.base, self.key, self.model = base, key, model
        self.local = base.startswith("http://127.0.0.1")      # a model on this computer can be slow to start answering

    def http(self, path, body=None):
        data = json.dumps(body).encode() if body is not None else None
        for attempt in range(4):
            request = urllib.request.Request(self.base + path, data, {
                "Content-Type": "application/json", "Authorization": "Bearer " + self.key, "User-Agent": "mcp-chat/1.0"})
            try:
                opener = LOCAL.open if self.local else urllib.request.urlopen
                with opener(request, timeout=600 if self.local else 180) as response:
                    return json.load(response)
            except urllib.error.HTTPError as e:
                text = e.read().decode(errors="replace")
                if e.code in (429, 503) and attempt < 3:
                    try:
                        wait = float(e.headers.get("Retry-After") or 5 * 2 ** attempt)
                    except ValueError:
                        wait = 5 * 2 ** attempt
                    if wait <= MAX_WAIT:
                        print("  (rate limit or busy: waiting %.0f s)" % wait)
                        time.sleep(wait)
                        continue
                raise Failed("The provider answered %d: %s" % (e.code, text[:600]))
            except OSError as e:
                raise Failed("Cannot reach %s: %s%s" % (self.base, e, " Is llama-server running?" if self.local else ""))
            except ValueError:
                raise Failed("The provider sent something that is not JSON.")

    def choose(self):
        ids = sorted(m["id"] for m in self.http("/models").get("data", []))
        if self.local and len(ids) == 1:
            self.model = ids[0]
            return
        print("\n".join("  " + i for i in ids))
        self.model = input("Model id (it must support tool calling): ").strip()
        if not self.model:
            raise Failed("No model chosen.")

    def ask(self, messages, tools):
        answer = self.http("/chat/completions", {"model": self.model, "messages": messages, "tools": tools})
        if not answer.get("choices"):
            raise Failed("The provider sent no answer: " + json.dumps(answer)[:600])
        return answer["choices"][0]["message"], answer.get("usage") or {}


def run_tool(mcp, allowed, call):
    """Runs one tool call of the model and returns the text to send back. A mistake of the model goes back to it as text."""
    name = call["function"]["name"]
    raw = call["function"].get("arguments") or "{}"
    print("  > %s %s" % (name, raw if len(raw) < 300 else raw[:300] + "..."))
    if name not in allowed:
        return "ERROR: there is no tool named " + name
    try:
        arguments = json.loads(raw)
    except ValueError as e:
        return "ERROR: the arguments are not valid JSON: %s" % e
    if arguments is None:
        arguments = {}
    if not isinstance(arguments, dict):
        return "ERROR: the arguments must be a JSON object"
    text, failed = mcp.call(name, arguments)
    if failed:
        print("    failed: " + text[:300])
        return "ERROR: " + text
    if len(text) > MAX_RESULT:
        print("    (long result: only the first %d of %d characters sent)" % (MAX_RESULT, len(text)))
        text = text[:MAX_RESULT] + "\n(cut off here: the result was longer)"
    return text


def answer(mcp, model, messages, tools):
    allowed = {t["function"]["name"] for t in tools}
    used = calls = 0
    for _ in range(MAX_STEPS):
        message, usage = model.ask(messages, tools)
        used += usage.get("total_tokens") or 0
        tool_calls = message.get("tool_calls") or []
        kept = {"role": "assistant", "content": message.get("content") or ""}
        if tool_calls:
            kept["tool_calls"] = tool_calls      # kept whole: Gemini needs the extra fields it puts in here back
        messages.append(kept)
        if not tool_calls:
            print("\n%s\n  (%d tool calls, %d tokens)\n" % (kept["content"] or "(empty answer)", calls, used))
            return
        for call in tool_calls:
            calls += 1
            messages.append({"role": "tool", "tool_call_id": call["id"], "content": run_tool(mcp, allowed, call)})
    print("\nStopped after %d steps.\n" % MAX_STEPS)


def main():
    parser = argparse.ArgumentParser(description="Chat with a cloud or local AI that can use the desktop app's MCP server.")
    parser.add_argument("provider", choices=sorted(PROVIDERS))
    parser.add_argument("--model", help="model id (default: the provider's, or choose from its list)")
    parser.add_argument("--read-only", action="store_true", help="only give the model the tools that look, not the ones that change")
    parser.add_argument("--port", type=int, default=8080, help="llama only: the port of llama-server (default 8080)")
    parser.add_argument("--mcp-url", default="http://127.0.0.1:17641/mcp", help=argparse.SUPPRESS)
    parser.add_argument("--base-url", help=argparse.SUPPRESS)
    options = parser.parse_args()

    base, variable, default = PROVIDERS[options.provider]
    if options.provider == "llama":
        base, key = "http://127.0.0.1:%d/v1" % options.port, os.environ.get(variable) or "none"
    else:
        key = secret(variable, options.provider + " API key")
    model = Model(options.base_url or base, key, options.model or default)
    mcp = Mcp(options.mcp_url, secret("MCP_TOKEN", "Token from the app's Settings > AI (MCP)"), "Cloud chat (" + options.provider + ")")
    listed = mcp.rpc("tools/list")["tools"]
    if options.read_only:
        listed = [t for t in listed if t.get("annotations", {}).get("readOnlyHint")]
    tools = [{"type": "function", "function": {"name": t["name"], "description": t["description"], "parameters": t["inputSchema"]}}
             for t in listed]
    if not model.model:
        model.choose()
    print("%s with %d tools. Empty line to quit, /new to start over.\n" % (model.model, len(tools)))

    system = {"role": "system", "content": mcp.instructions}
    messages = [system]
    while True:
        try:
            question = input("You: ").strip()
        except EOFError:
            break
        if not question:
            break
        if question == "/new":
            messages = [system]
            continue
        before = len(messages)
        messages.append({"role": "user", "content": question})
        try:
            answer(mcp, model, messages, tools)
        except Failed as e:
            del messages[before:]      # a half-finished exchange would be refused next time
            print("\n%s\n(Changes already made stay; undo them in the app.)\n" % e)


if __name__ == "__main__":
    try:
        main()
    except Failed as problem:
        sys.exit(str(problem))
    except KeyboardInterrupt:
        sys.exit("")
