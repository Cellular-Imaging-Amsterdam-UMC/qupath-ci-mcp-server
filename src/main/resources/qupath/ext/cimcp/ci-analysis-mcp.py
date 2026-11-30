"""Stdio MCP adapter for the active local QuPath CI MCP Server."""

import argparse
import json
import socket
import struct
import sys
from pathlib import Path


VERSIONS = ("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
MAX_FRAME = 2 * 1024 * 1024
TOKEN_NEUTRAL = {"_list_tools", "ci_list_skills", "ci_read_skill"}
class QuPathConnection:
    def __init__(self, descriptor):
        self.descriptor = descriptor
        self.token = None


def receive(connection, size):
    with connection.makefile("rb") as stream:
        header = stream.read(4)
        if len(header) != 4:
            raise OSError("Incomplete response from QuPath.")
        count = struct.unpack(">I", header)[0]
        if not 1 <= count <= size:
            raise OSError("Unexpected response size from QuPath.")
        payload = stream.read(count)
        if len(payload) != count:
            raise OSError("Incomplete response from QuPath.")
    return json.loads(payload)


def request_qupath(session, tool_name, arguments):
    try:
        descriptor = json.loads(session.descriptor.read_text(encoding="utf-8"))
        port = descriptor["port"]
        token = descriptor["token"]
        if descriptor["version"] != 2 or type(port) is not int or not 1 <= port <= 65535 or not isinstance(token, str):
            raise ValueError("Invalid session descriptor.")
    except (OSError, ValueError, KeyError, TypeError):
        return {"error": "Open CI Analysis or CI Workflow with a local project and check the CI MCP Server status."}
    if session.token is not None and token != session.token and tool_name not in TOKEN_NEUTRAL | {"get_context", "workflow_context"}:
        return {"error": "The QuPath session changed. Call get_context and check the active project before continuing."}
    message = json.dumps({"token": token, "tool": tool_name, "arguments": arguments},
                         ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    if len(message) > MAX_FRAME:
        return {"error": "The request is too large."}
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=3) as connection:
            connection.settimeout(25)
            connection.sendall(struct.pack(">I", len(message)) + message)
            reply = receive(connection, MAX_FRAME)
            if "result" in reply and tool_name not in TOKEN_NEUTRAL:
                session.token = token
            return reply
    except (OSError, ValueError):
        return {"error": "The local QuPath session is unavailable. Check CI MCP Server in QuPath and try again."}


def dispatch(method, params, session):
    if method == "initialize":
        requested = params.get("protocolVersion")
        return {
            "protocolVersion": requested if requested in VERSIONS else VERSIONS[0],
            "capabilities": {"tools": {}, "resources": {}},
            "serverInfo": {"name": "qupath-ci", "version": "0.1.0"},
            "instructions": "Open CI Analysis or CI Workflow in a local QuPath project to enable its tools.",
        }
    if method == "ping":
        return {}
    if method == "resources/list":
        items = request_qupath(session, "ci_list_skills", {}).get("result", [])
        return {"resources": [{**item, "mimeType": "text/markdown"} for item in items]}
    if method == "resources/read":
        uri = params.get("uri", "")
        if not isinstance(uri, str) or not uri.startswith("qupath-ci-skill://") or not uri.endswith("/SKILL.md"):
            raise ValueError("Choose a URI from resources/list.")
        name = uri.removeprefix("qupath-ci-skill://").removesuffix("/SKILL.md")
        reply = request_qupath(session, "ci_read_skill", {"name": name})
        if "error" in reply:
            raise ValueError(reply["error"])
        return {"contents": [{"uri": uri, "mimeType": "text/markdown", "text": reply["result"]["content"]}]}
    if method == "tools/list":
        return {"tools": request_qupath(session, "_list_tools", {}).get("result", [])}
    if method == "tools/call":
        name = params.get("name")
        arguments = params.get("arguments", {})
        if not isinstance(name, str) or name.startswith("_") or not isinstance(arguments, dict):
            raise ValueError("Unknown tool or invalid arguments.")
        reply = request_qupath(session, name, arguments)
        if "error" in reply:
            return {"isError": True, "content": [{"type": "text", "text": reply["error"]}]}
        value = reply["result"]
        picture = value.pop("image_data", None) if name == "read_result" else None
        content = [{"type": "text", "text": json.dumps(value, ensure_ascii=False)}]
        if picture is not None:
            content.append({"type": "image", "data": picture, "mimeType": "image/png"})
        return {"content": content}
    raise LookupError("Method not found.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--session", required=True, type=Path)
    session = QuPathConnection(parser.parse_args().session)
    stream = sys.stdin.buffer
    while raw := stream.readline(MAX_FRAME + 1):
        if len(raw) > MAX_FRAME:
            print("An MCP message exceeded the input limit.", file=sys.stderr)
            return
        request_id = None
        try:
            request = json.loads(raw)
            if not isinstance(request, dict) or request.get("jsonrpc") != "2.0" or not isinstance(request.get("method"), str):
                raise TypeError("Invalid request.")
            if "id" not in request:
                continue
            request_id = request["id"]
            params = request.get("params", {})
            if not isinstance(params, dict):
                raise ValueError("Invalid parameters.")
            response = {"result": dispatch(request["method"], params, session)}
        except json.JSONDecodeError:
            response = {"error": {"code": -32700, "message": "Parse error."}}
        except TypeError as error:
            response = {"error": {"code": -32600, "message": str(error)}}
        except LookupError as error:
            response = {"error": {"code": -32601, "message": str(error)}}
        except ValueError as error:
            response = {"error": {"code": -32602, "message": str(error)}}
        payload = json.dumps({"jsonrpc": "2.0", "id": request_id, **response},
                             ensure_ascii=False).encode("utf-8")
        sys.stdout.buffer.write(payload + b"\n")
        sys.stdout.buffer.flush()


if __name__ == "__main__":
    main()
