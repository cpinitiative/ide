"""End-to-end tests of a built server: build.sh DIST && JAVA_LITE=DIST pytest test"""

import json
import os
import re
import socket
import subprocess
import time
from pathlib import Path

import pytest

URI = "file:///workspace/main.java"
DIST = Path(os.environ.get("JAVA_LITE", Path(__file__).parent.parent / "dist"))


class Client:
    def __init__(self, reader, writer):
        self.reader, self.writer = reader, writer
        self.last_id = 0
        self.version = 0
        self.notifications = []
        self.call("initialize", {"capabilities": {}})
        self.notify("initialized", {})

    def send(self, message):
        body = json.dumps({"jsonrpc": "2.0", **message}).encode()
        self.writer.write(b"Content-Length: %d\r\n\r\n%s" % (len(body), body))
        self.writer.flush()

    def receive(self):
        length = 0
        while (line := self.reader.readline()) != b"\r\n":
            if not line:
                raise EOFError
            length = int(line.split(b":")[1])
        return json.loads(self.reader.read(length))

    def notify(self, method, params):
        self.send({"method": method, "params": params})

    def request(self, method, params):
        self.last_id += 1
        self.send({"id": self.last_id, "method": method, "params": params})
        return self.last_id

    def response(self, id):
        while (message := self.receive()).get("id") != id:
            self.notifications.append(message)
        return message

    def call(self, method, params):
        response = self.response(self.request(method, params))
        assert "error" not in response, response
        return response["result"]

    def open(self, text):
        """Opens a file; @@ marks the position that later calls are about."""
        text, _, after = text.partition("@@")
        self.position = position(text, len(text))
        self.text = text + after
        self.version += 1
        self.notify("textDocument/didOpen", {"textDocument": {"uri": URI, "languageId": "java", "version": self.version, "text": self.text}})

    def change(self, start, end, text):
        self.notify("textDocument/didChange", {
            "textDocument": {"uri": URI, "version": 2},
            "contentChanges": [{"range": {"start": start, "end": end}, "text": text}],
        })

    def at(self, method, **params):
        return self.call("textDocument/" + method, {"textDocument": {"uri": URI}, "position": self.position, **params})

    def completions(self):
        return self.at("completion")["items"]

    def diagnostics(self):
        self.notifications.clear()
        while (message := self.receive()).get("method") != "textDocument/publishDiagnostics":
            pass
        return message["params"]["diagnostics"]

    def close(self):
        self.reader.close()
        self.writer.close()


def position(text, offset):
    before = text[:offset]
    return {"line": before.count("\n"), "character": offset - (before.rfind("\n") + 1)}


def apply(text, item):
    """What the editor does with a completion item, minus the snippet placeholders."""
    for edit in sorted([item["textEdit"], *item.get("additionalTextEdits", [])], key=lambda e: -e["range"]["start"]["line"]):
        lines = text.split("\n")
        start, end = edit["range"]["start"], edit["range"]["end"]
        offsets = [sum(len(line) + 1 for line in lines[:p["line"]]) + p["character"] for p in (start, end)]
        text = text[:offsets[0]] + re.sub(r"\$\{\d+:?([^}]*)\}", r"\1", edit["newText"]) + text[offsets[1]:]
    return text


@pytest.fixture(scope="module")
def server(tmp_path_factory):
    path = str(tmp_path_factory.mktemp("java-lite") / "socket")
    process = subprocess.Popen([DIST / "java-lite", "--listen", path])
    clients = []

    def connect():
        for _ in range(100):
            connection = socket.socket(socket.AF_UNIX)
            try:
                connection.connect(path)
                break
            except (FileNotFoundError, ConnectionRefusedError):
                time.sleep(0.05)
        connection.settimeout(30)
        client = Client(connection.makefile("rb"), connection.makefile("wb"))
        client.connection = connection
        clients.append(client)
        return client

    yield connect
    assert process.poll() is None, "the server crashed"
    process.kill()
    process.wait()


@pytest.fixture
def client(server):
    client = server()
    yield client
    client.close()
    client.connection.close()


def main(body, imports="import java.util.*;"):
    return imports + "\npublic class Solution {\n  public static void main(String[] args) {\n    " + body + "\n  }\n}\n"


# Completion


def completion_cases():
    text = (Path(__file__).parent / "completion.txt").read_text()
    for case in text.split("\n=== ")[1:]:
        header, code = case.split("\n", 1)
        name, first, wanted, unwanted = (field.strip() for field in header.split("|"))
        yield pytest.param(first, wanted.split(), unwanted.split(), code, id=name)


@pytest.mark.parametrize("first,wanted,unwanted,code", list(completion_cases()))
def test_completion(client, first, wanted, unwanted, code):
    client.open(code)
    labels = [item["label"] for item in client.completions()]
    assert not first or labels[0] == first
    assert set(wanted) <= set(labels)
    assert not set(unwanted) & set(labels)


def test_completion_adds_the_import_and_the_result_compiles(client):
    client.open("import java.io.*;\n\nclass A { Object f() { return new Hash@@ } }\n")
    item = next(i for i in client.completions() if i["label"] == "HashMap" and i["labelDetails"]["detail"] == "()")
    text = apply(client.text, item)
    assert text == "import java.io.*;\nimport java.util.HashMap;\n\nclass A { Object f() { return new HashMap<>() } }\n"


def test_completion_does_not_import_what_is_visible_or_ambiguous(client):
    client.open("import java.util.*;\nclass A { Arr@@ }\n")
    assert all("additionalTextEdits" not in i for i in client.completions() if i["label"] == "ArrayList")
    client.open("class List {}\nclass A { Lis@@ }\n")
    edits = [i["textEdit"]["newText"] for i in client.completions() if i["label"] == "List"]
    assert sorted(edits) == ["List", "java.util.List"]


def test_resolve_adds_documentation(client):
    client.open(main("new TreeMap<Integer, Integer>().floorK@@"))
    item = client.call("completionItem/resolve", client.completions()[0])
    assert "greatest key less than or equal" in item["documentation"]["value"]


# Diagnostics


@pytest.mark.parametrize("text,expected", [
    (main("System.out.println(args.length);", ""), []),
    ("package some.where;\nimport java.util.*;\npublic class Any { record P(int x) {} List<P> l; }\n", []),
    (main("int x = 1", ""), ['Syntax error, insert ";" to complete BlockStatements']),
    (main("int x; System.out.println(x);", ""), ["The local variable x may not have been initialized"]),
    (main("Thread.sleep(1);", ""), ["Unhandled exception type InterruptedException"]),
    (main("int unused = 1;", ""), ["The value of the local variable unused is not used"]),
    (main('int x = "a"; x++;', ""), ["Type mismatch: cannot convert from String to int"]),
    ("sealed interface S permits A, B {}\nrecord A(int a) implements S {}\nrecord B(int b) implements S {}\n"
     "class C { int f(S s) { return switch (s) { case A(int a) -> a; case B(var b) -> b; }; } }\n", []),
])
def test_diagnostics(client, text, expected):
    client.open(text)
    assert [d["message"] for d in client.diagnostics()] == expected


def test_brackets_that_nest_nothing_do_not_count_as_nesting(client):
    shifts = ", ".join(["1 << 3"] * 150)
    client.open("class A { int[] a = {" + shifts + "}; String s = \"" + "(" * 300 + "\"; /* " + "<" * 300 + " */ int x = y; }")
    assert [d["message"] for d in client.diagnostics()] == ["y cannot be resolved to a variable"]


def test_incremental_changes_in_utf16_units(client):
    client.open('class A {\r\n  String s = "\U0001f600"; int x = y;\n}\n')
    [diagnostic] = client.diagnostics()
    assert diagnostic["range"] == {"start": {"line": 1, "character": 27}, "end": {"line": 1, "character": 28}}
    client.change(diagnostic["range"]["start"], diagnostic["range"]["end"], "1")
    assert client.diagnostics() == []


def test_quick_fix_imports_a_type(client):
    client.open("class A { List<Integer> x; }\n")
    [diagnostic] = client.diagnostics()
    [action] = client.at("codeAction", range=diagnostic["range"], context={"diagnostics": [diagnostic]})
    assert action["edit"]["changes"][URI][0]["newText"].strip() == "import java.util.List;"


# Other features


def test_signature_help(client):
    client.open(main("Map<String, Integer> m = null; m.putIfAbsent(f(1, 2), @@"))
    help = client.at("signatureHelp")
    assert help["signatures"][0]["label"] == "putIfAbsent(String key, Integer value) : Integer"
    assert help["activeParameter"] == 1
    client.open(main("System.out.println(1)@@;"))
    assert client.at("signatureHelp") is None


@pytest.mark.parametrize("body,expected", [
    ("int count = 1; System.out.println(cou@@nt);", "int count"),
    ("va@@r x = new int[0];", "int[]"),
    ("Integer.pars@@eInt(args[0]);", "int Integer.parseInt(String s)"),
    ("var m = Map.of(1, List.of(\"\")); for (var e : m.entrySet()) e.get@@Value();", "List<String> Map.Entry<Integer,List<String>>.getValue()"),
])
def test_hover(client, body, expected):
    client.open(main(body))
    assert client.at("hover")["contents"]["value"].split("\n")[1] == expected


def test_navigation(client):
    client.open("class A {\n  int size;\n  int f(int size) { return size + this.si@@ze; }\n  int g() { return size; }\n}\n")
    lines = lambda found: [x["range"]["start"]["line"] for x in found]
    assert lines(client.at("definition")) == [1]
    assert lines(client.at("references", context={"includeDeclaration": True})) == [1, 2, 3]
    assert lines(client.at("documentHighlight")) == [1, 2, 3]
    [outline] = client.at("documentSymbol")
    assert [c["name"] for c in outline["children"]] == ["size", "f(int)", "g()"]


# Isolation


def endless_lambdas(depth):
    overloads = "".join(f"static <T, R> R f({t} g) {{ return null; }} " for t in ("Function<T, R>", "Supplier<R>", "BiFunction<T, T, R>"))
    calls = "1"
    for i in range(depth):
        calls = f"f(x{i} -> {calls})"
    return "import java.util.function.*; class A { " + overloads + "void m() { var z = " + calls + "; } }"


def test_sessions_do_not_see_each_other(server):
    a, b = server(), server()
    a.open("class A { int first; void f() { fir@@ } }")
    b.open("class A { int second; void f() { fir@@ } }")
    assert "first" in [i["label"] for i in a.completions()]
    assert "first" not in [i["label"] for i in b.completions()]


def test_endless_inference_is_cut_short_and_others_keep_working(server):
    attackers = [server() for _ in range(3)]
    for attacker in attackers:
        attacker.open(endless_lambdas(30))
        for _ in range(50):
            attacker.request("textDocument/semanticTokens/full", {"textDocument": {"uri": URI}})
    victim = server()
    latencies = []
    for _ in range(40):
        start = time.monotonic()
        victim.open("class A { void f(String s) { s.@@ } }")
        assert len(victim.completions()) > 50
        latencies.append(time.monotonic() - start)
        time.sleep(0.2)
    print("latencies", [round(x, 2) for x in latencies])
    # At first each attacker gets the full timeout, then less and less.
    assert max(latencies) < 10
    assert sorted(latencies)[len(latencies) // 2] < 1
    assert attackers[0].response(attackers[0].last_id)["error"]["code"] == -32800


def test_a_session_recovers_from_a_program_that_times_out(client):
    client.open(endless_lambdas(30))
    for _ in range(8):
        client.request("textDocument/semanticTokens/full", {"textDocument": {"uri": URI}})
    # Takes longer than what a session is left with after so many timeouts.
    methods = "".join(
        "static Map<Integer, List<String>> f%d(List<String> l) { return l.stream().map(s -> s + 1)"
        ".collect(Collectors.groupingBy(s -> s.length(), TreeMap::new, Collectors.toList())); }\n" % i for i in range(150)
    )
    deadline = time.monotonic() + 60
    while True:
        client.open("import java.util.*;\nimport java.util.stream.*;\nclass A {\n" + methods + "int x = y; }")
        if client.diagnostics():
            break
        assert time.monotonic() < deadline
        time.sleep(3)


@pytest.mark.parametrize("data", [b"x" * 4_000_000, None], ids=["sends-too-much", "does-not-read"])
def test_a_greedy_client_only_ends_its_own_session(server, data):
    greedy, victim = server(), server()
    victim.open("class A { void f(String s) { s.trim@@ } }")
    greedy.open(endless_lambdas(30) if data else "class A { void f(String s) { s. } }")
    with pytest.raises((ConnectionError, TimeoutError)):
        for _ in range(20_000):
            if data:
                greedy.notify("textDocument/didOpen", {"textDocument": {"uri": URI, "text": data.decode()}})
            greedy.request("textDocument/completion", {"textDocument": {"uri": URI}, "position": {"line": 0, "character": 31}})
    assert victim.completions()[0]["label"] == "trim"


@pytest.mark.parametrize("text", [
    "class A { int x = " + "(" * 50_000,
    "class A { " + "List<" * 20_000,
    "class A { void f() " + "{" * 100_000,
    "class A { String s = " + "+".join(['"a"'] * 15_000) + "; }",
    "class A { void f() { a" + ".b()" * 40_000 + "; } }",
    "class A extends B {} class B extends A {} interface I<T extends I<T>> {}",
    "class A { \0 \uffff /* \\u12",
    "x" * 1_000_000,
], ids=["parentheses", "type-arguments", "braces", "concatenation", "calls", "cycles", "garbage", "huge"])
def test_odd_programs(client, text):
    client.open(text)
    client.diagnostics()
    client.at("completion")
    client.open("class A { void f(String s) { s.trim@@ } }")
    assert client.completions()[0]["label"] == "trim"


def test_bad_messages_only_end_their_own_session(server):
    for data in (b"Content-Length: 999999999\r\n\r\n", b"Content-Length: 5\r\n\r\n{\"a\":", b"Content-Length: x\r\n\r\n", b"a" * 100_000):
        client = server()
        client.connection.sendall(data)
        with pytest.raises((EOFError, ConnectionError)):
            client.receive()
    client = server()
    client.send({"method": "textDocument/didChange", "params": {"contentChanges": 7}})
    client.send({"id": 7, "method": "textDocument/completion", "params": []})
    assert client.response(7)["error"]
    client.close()  # without saying goodbye
    server().open("class A {}")


def test_canceled_requests_are_answered(client):
    client.open(endless_lambdas(30))
    first = client.request("textDocument/semanticTokens/full", {"textDocument": {"uri": URI}})
    second = client.request("textDocument/semanticTokens/full", {"textDocument": {"uri": URI}})
    start = time.monotonic()
    client.notify("$/cancelRequest", {"id": second})
    assert client.receive() == {"jsonrpc": "2.0", "id": second, "error": {"code": -32800, "message": "Canceled"}}
    assert time.monotonic() - start < 2
    client.response(first)
