"""End-to-end tests of a built server: build.sh DIST && JAVA_LITE=DIST pytest test"""

import json
import os
import re
import socket
import subprocess
import time
from pathlib import Path
from random import Random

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


def apply_edits(text, edits):
    """Offsets are in UTF-16 code units. Insertions at the same place are applied in the order of the list."""
    data = text.encode("utf-16-le", "surrogatepass")
    lines = [0, *(i + 2 for i in range(0, len(data), 2) if data[i : i + 2] == b"\n\0")]
    offset = lambda p: lines[p["line"]] + 2 * p["character"]
    for edit in sorted(reversed(edits), key=lambda e: -offset(e["range"]["start"])):
        data = data[: offset(edit["range"]["start"])] + edit["newText"].encode("utf-16-le") + data[offset(edit["range"]["end"]) :]
    return data.decode("utf-16-le", "surrogatepass")


@pytest.fixture(scope="module")
def server(tmp_path_factory):
    path = str(tmp_path_factory.mktemp("java-lite") / "socket")
    # Most tests wait for diagnostics; no need to wait for a pause in the typing.
    env = {**os.environ, "JDK_JAVA_OPTIONS": "-Djavalite.diagnosticsDelay=20"}
    process = subprocess.Popen([DIST / "java-lite", "--listen", path], env=env)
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


# Formatting


SPACES = {"tabSize": 4, "insertSpaces": True}


def reformat(client, text, method="formatting", options=SPACES, **params):
    client.open(text)
    return apply_edits(client.text, client.at(method, options=options, **params))


def formatting_cases():
    text = (Path(__file__).parent / "formatting.txt").read_text()
    for case in text.split("\n=== ")[1:]:
        name, code = case.split("\n", 1)
        before, after = (code + "\n").removesuffix("\n\n").split("\n---\n")
        yield pytest.param(before + "\n", after.rstrip("\n") + "\n", id=name)


@pytest.mark.parametrize("before,after", list(formatting_cases()))
def test_formatting_is_that_of_jdtls(client, before, after):
    assert reformat(client, before) == after
    assert reformat(client, after) == after
    assert reformat(client, before.replace("\n", "\r\n")) == after.replace("\n", "\r\n")


def test_formatting_options_and_the_end_of_the_file(client):
    assert reformat(client, "class A{int x;}", options={"tabSize": 4, "insertSpaces": False}) == "class A {\n\tint x;\n}"
    assert reformat(client, "class A{int x;}\n\n\n", options={"tabSize": 2, "insertSpaces": True}) == "class A {\n  int x;\n}\n"


def test_formatting_leaves_out_what_does_not_change(client):
    client.open("class A {\n  int x;\n\n    int y= 1;\n}\n")
    assert client.at("formatting", options=SPACES) == [
        {"range": {"start": {"line": 1, "character": 2}, "end": {"line": 1, "character": 2}}, "newText": "  "},
        {"range": {"start": {"line": 3, "character": 9}, "end": {"line": 3, "character": 9}}, "newText": " "},
    ]


def test_formatting_a_range(client):
    code = "class A {\n    int x=1;\nint y=2;\n    int z=3;\n}\n"
    second = {"start": {"line": 2, "character": 0}, "end": {"line": 2, "character": 8}}
    assert reformat(client, code, "rangeFormatting", range=second) == code.replace("int y=2", "    int y = 2")


def test_formatting_does_not_break_programs(client):
    # Eclipse's formatter throws an exception.
    unterminated = 'class A{\nString s="""\n  abc\n;\nint  x;\n}\n'
    assert reformat(client, unterminated) == unterminated
    # It would only indent the first line of the text block, and so change the others.
    code = 'class A {\n  String s="""\n  a\n  b\n""";\n}\n'
    half = {"start": {"line": 1, "character": 0}, "end": {"line": 2, "character": 0}}
    assert reformat(client, code, "rangeFormatting", range=half) == code
    # It would move code into the unterminated string.
    code = 'class A{\nsta"tic int f(int x){\nreturn x;\n}\n}\n'
    assert reformat(client, code).split("\n")[1] == 'sta"tic int f(int x){'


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
    # The compiler's code generator throws an exception.
    ("record P(int x, Strin y) {}\nclass A { boolean f(Object o) { return o instanceof P(int a, String b) && a > 0; } }\n",
     ["Strin cannot be resolved to a type"]),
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


# Quick fixes


def quick_fixes(client, text):
    """The program after each fix that is offered for the first error or, without errors, warning."""
    client.open(text)
    [diagnostic, *_] = sorted(client.diagnostics(), key=lambda d: d["severity"])
    client.fixed = diagnostic["message"]
    actions = client.at("codeAction", range=diagnostic["range"], context={"diagnostics": [diagnostic]})
    assert sum(action.get("isPreferred", False) for action in actions) <= 1
    return {action["title"]: apply_edits(client.text, action["edit"]["changes"][URI]) for action in actions}


@pytest.mark.parametrize("title,before,after", [
    ("Import 'List' (java.util)", "class A { List<Integer> x; }", "import java.util.List;\n\nclass A { List<Integer> x; }"),
    ("Import all missing types", "import java.math.*;\nclass A { List<Integer> x = new ArrayList<>(); File f; Foo g; }",
     "import java.io.File;\nimport java.math.*;\nimport java.util.ArrayList;\nimport java.util.List;\nclass A { List<Integer> x = new ArrayList<>(); File f; Foo g; }"),
    # The error in the lambda expression only shows up when Map is known.
    ("Import all missing types", "class A { void f(Map<Integer, List<Integer>> m) { m.computeIfAbsent(1, k -> new ArrayList<>()); } }",
     "import java.util.ArrayList;\nimport java.util.List;\nimport java.util.Map;\n\nclass A { void f(Map<Integer, List<Integer>> m) { m.computeIfAbsent(1, k -> new ArrayList<>()); } }"),
    ("Import 'RoundingMode' (java.math)", "class A { Object x = RoundingMode.UP; }", "import java.math.RoundingMode;\n\nclass A { Object x = RoundingMode.UP; }"),
    ("Remove unused import", "import java.util.List;\nimport java.io.*;\nclass A { File f; }", "import java.io.*;\nclass A { File f; }"),
    ("Remove all unused imports", "import java.util.List; import java.util.*;\nimport java.io.*;\nclass A { }", " \nclass A { }"),
    ("Add 'throws InterruptedException'", "class A { void f(int x) { Thread.sleep(1); } }", "class A { void f(int x) throws InterruptedException { Thread.sleep(1); } }"),
    ("Add 'throws InterruptedException'", "class A { void f() throws java.io.IOException { Thread.sleep(1); } }",
     "class A { void f() throws java.io.IOException, InterruptedException { Thread.sleep(1); } }"),
    ("Surround with try/catch (InterruptedException)", "class A {\n\tvoid f(Object e) {\n\t\tfor (;;) {\n\t\t\tThread.sleep(1);\n\t\t}\n\t}\n}",
     "class A {\n\tvoid f(Object e) {\n\t\tfor (;;) {\n\t\t\ttry {\n\t\t\t\tThread.sleep(1);\n\t\t\t} catch (InterruptedException exception) {\n"
     "\t\t\t\tthrow new RuntimeException(exception);\n\t\t\t}\n\t\t}\n\t}\n}"),
    ("Surround with try/catch (IOException)", "class A {\r\n  int f() {\r\n    int c = System.in.read();\r\n    return c;\r\n  }\r\n}",
     "import java.io.IOException;\r\n\r\nclass A {\r\n  int f() {\r\n    int c;\r\n    try {\r\n      c = System.in.read();\r\n    } catch (IOException e) {\r\n"
     "      throw new RuntimeException(e);\r\n    }\r\n    return c;\r\n  }\r\n}"),
    ("Surround with try/catch (IOException)", "import java.io.*;\nclass A {\n\tint f() {\n\t\tvar c = System.in\n\t\t\t.read();\n\t\treturn c;\n\t}\n}",
     "import java.io.*;\nclass A {\n\tint f() {\n\t\tint c;\n\t\ttry {\n\t\t\tc = System.in\n\t\t\t\t.read();\n\t\t} catch (IOException e) {\n"
     "\t\t\tthrow new RuntimeException(e);\n\t\t}\n\t\treturn c;\n\t}\n}"),
    ("Add cast to 'int'", "class A { int f(long x) { return x; } }", "class A { int f(long x) { return (int) x; } }"),
    ("Add cast to 'int'", "class A { int f(long x) { return x * 2; } }", "class A { int f(long x) { return (int) (x * 2); } }"),
    ("Add cast to 'int'", "class A { int f(long x) { return (x + 2); } }", "class A { int f(long x) { return (int) (x + 2); } }"),
    ("Add cast to 'int'", "class A { char f(String s, long x) { return s.charAt(x % 3); } }", "class A { char f(String s, long x) { return s.charAt((int) (x % 3)); } }"),
    ("Change type of 'x' to 'long'", "class A { void f(long n) { int x = 2 * n; } }", "class A { void f(long n) { long x = 2 * n; } }"),
    ("Change type of 'x' to 'long'", "class A { int x = 0; void f(long n) { this.x = x + n; } }", "class A { long x = 0; void f(long n) { this.x = x + n; } }"),
    ("Change method return type to 'long'", "class A { int f(long x) { return x; } }", "class A { long f(long x) { return x; } }"),
    ("Change method return type to 'int[]'", "class A { void f() { return new int[1]; } }", "class A { int[] f() { return new int[1]; } }"),
    ("Add cast to 'long'", "class A { Long x = 1; }", "class A { Long x = (long) 1; }"),
    ("Convert with 'intValue()'", "class A { int f(Long x) { return x; } }", "class A { int f(Long x) { return x.intValue(); } }"),
    ("Convert with 'intValue()'", "class A { int f(Object x) { return (Long) x; } }", "class A { int f(Object x) { return ((Long) x).intValue(); } }"),
    ("Convert with 'intValue()'", "class A { int f(Long x) { return x++; } }", "class A { int f(Long x) { return (x++).intValue(); } }"),
    ("Change to 'length'", "class A { int f(int[] a) { return a.length(); } }", "class A { int f(int[] a) { return a.length; } }"),
    ("Change to 'length()'", "class A { int f(String a) { return a.length; } }", "class A { int f(String a) { return a.length(); } }"),
    ("Change to 'length'", "class A { int f(int[] a) { return a.lenght; } }", "class A { int f(int[] a) { return a.length; } }"),
    ("Change to 'length'", "class A { int f(String a) { return a.lenght(); } }", "class A { int f(String a) { return a.length(); } }"),
    ("Change to 'count'", "class A { static int count; void f() { conut++; } }", "class A { static int count; void f() { count++; } }"),
    ("Change to 'String'", "class A { string s; }", "class A { String s; }"),
    ("Change to 'ArrayList' (java.util)", "class A { ArayList<String> s; }", "import java.util.ArrayList;\n\nclass A { ArrayList<String> s; }"),
    ("Change to 'Integer'", "class A { int x = Intger.MAX_VALUE; }", "class A { int x = Integer.MAX_VALUE; }"),
    ("Change to 'System'", "class A { void f() { system.out.println(); } }", "class A { void f() { System.out.println(); } }"),
    ("Change 'n' to 'static'", "class A { private int n; static int f() { return n; } }", "class A { private static int n; static int f() { return n; } }"),
    ("Change 'g()' to 'static'", "class A { <T> int g(T x) { return 1; } static int f() { return g(1); } }", "class A { static <T> int g(T x) { return 1; } static int f() { return g(1); } }"),
    ("Create local variable 'x'", "class A { void f() { System.out.println(x); } }", "class A { void f() { int x = 0;\nSystem.out.println(x); } }"),
    ("Create local variable 'x'", "class A { void f() { x = 1.5; } }", "class A { void f() { double x = 1.5; } }"),
    ("Create local variable 'i'", "class A { void f() { for (i = 0; ; ) { } } }", "class A { void f() { for (int i = 0; ; ) { } } }"),
    ("Create local variable 'ok'", "class A {\n\tvoid f() {\n\t\tif (ok) f();\n\t}\n}", "class A {\n\tvoid f() {\n\t\tboolean ok = false;\n\t\tif (ok) f();\n\t}\n}"),
    # The compiler knows nothing about f either.
    ("Create method 'g'", "class A {\n\tvoid h() { f(g(1)); }\n}", "class A {\n\tvoid h() { f(g(1)); }\n\n\tint g(int a) {\n\t\treturn 0;\n\t}\n}"),
    ("Create field 'dp'", "class A {\n  static int n;\n  static void f() { dp[n][1] = 3L; }\n}", "class A {\n  static long[][] dp;\n  static int n;\n  static void f() { dp[n][1] = 3L; }\n}"),
    ("Create field 'next'", "class A {\n  B b;\n  void f() { b.next = b; }\n}\nclass B {\n}", "class A {\n  B b;\n  void f() { b.next = b; }\n}\nclass B {\n  B next;\n}"),
    ("Create method 'g'", "class A {\n  static int f(int[] a) {\n    return g(a, 2);\n  }\n}",
     "class A {\n  static int f(int[] a) {\n    return g(a, 2);\n  }\n\n  static int g(int[] a, int b) {\n    return 0;\n  }\n}"),
    ("Initialize variable 'x'", "class A { int f() { int x; return x; } }", "class A { int f() { int x = 0; return x; } }"),
    ("Add return statement", "class A {\n\tString f() {\n\t}\n}", "class A {\n\tString f() {\n\t\treturn null;\n\t}\n}"),
    ("Add return statement", "class A {\n\tint f() {\n\t} // {}\n}", "class A {\n\tint f() {\n\t\treturn 0;\n\t} // {}\n}"),
    ("Change to 'return 0;'", "class A { int f(int x) { if (x > 0) return; return 1; } }", "class A { int f(int x) { if (x > 0) return 0; return 1; } }"),
])
def test_quick_fix(client, title, before, after):
    fixes = quick_fixes(client, before)
    assert fixes.get(title) == after, list(fixes)
    client.open(after)
    assert client.fixed not in [d["message"] for d in client.diagnostics()]


def test_quick_fixes_leave_the_code_inside_alone(client):
    client.open("class A { void f(int[] x) { Thread.sleep(1L + 1); x[0] = 1L + 1; } }")
    diagnostics = client.diagnostics()
    for action in client.at("codeAction", context={"diagnostics": diagnostics}):
        for edit in action["edit"]["changes"][URI]: assert edit["range"]["start"] == edit["range"]["end"]


def test_a_cast_that_can_overflow_is_not_preferred(client):
    for text, preferred in [
        ("class A { int f(long x) { return x; } }", "Change method return type to 'long'"),
        ("class A { int f(long x) { int a = 1, b = x; return a + b; } }", None),
        ("class A implements Comparable<A> { long x; public int compareTo(A a) { return x - a.x; } }", None),
        ("class A { int f(Long x) { return x; } }", "Change method return type to 'long'"),
        ("class A { char f(char x) { return x + 1; } }", "Add cast to 'char'"),
    ]:
        client.open(text)
        [diagnostic] = client.diagnostics()
        actions = client.at("codeAction", context={"diagnostics": [diagnostic]})
        assert [a["title"] for a in actions if a.get("isPreferred")] == ([preferred] if preferred else []), text


def test_a_missing_type_can_be_imported_where_a_field_is_used(client):
    client.open("class A { static class Item { } static List<Item> items; void f() { items.add(null); } }")
    diagnostic = client.diagnostics()[-1]
    assert diagnostic["range"]["start"]["character"] == 68
    actions = client.at("codeAction", context={"diagnostics": [diagnostic]})
    assert [a["title"] for a in actions] == ["Import 'List' (java.util)"]


@pytest.mark.parametrize("text", [
    # compareTo cannot throw, and there is no statement in the lambda expression
    "class A implements Comparable<A> { public int compareTo(A a) { java.util.concurrent.Callable<Integer> c = null; Runnable r = () -> c.call(); return 0; } }",
    # the second variable is still needed
    "class A { void f(java.io.Reader r) { Runnable q = () -> { int a = r.read(), b = 1; System.out.println(b); }; } }",
    "class A { int x = \"a\"; }",
    "class A { void f() { foo.bar = 1; } }",
])
def test_no_quick_fix(client, text):
    assert quick_fixes(client, text) == {}


def test_code_actions_respect_the_requested_kind(client):
    client.open("import java.util.*;\nimport java.io.*;\nclass A { File f; }\n")
    [diagnostic] = client.diagnostics()
    ask = lambda only: client.at("codeAction", range=diagnostic["range"], context={"diagnostics": [diagnostic], "only": [only]})
    assert ask("refactor") == []
    assert ask("source") == ask("source.organizeImports")
    [action] = ask("source.organizeImports")
    assert apply_edits(client.text, action["edit"]["changes"][URI]) == "import java.io.*;\nclass A { File f; }\n"


# Rename


def rename_here(client, name):
    """The edits, or why it is refused."""
    response = client.response(client.request("textDocument/rename", {"textDocument": {"uri": URI}, "position": client.position, "newName": name}))
    if "error" in response:
        assert response["error"]["code"] == -32803
        return response["error"]["message"]
    return response["result"]["changes"][URI]


@pytest.mark.parametrize("before,after", [
    ("class A { int x; int f(int @@x) { return x + this.x; } }", "class A { int x; int f(int z) { return z + this.x; } }"),
    ("class A { int x@@; int f(int x) { return x + this.x; } }", "class A { int z; int f(int x) { return x + this.z; } }"),
    ("class A { static int x; static class B { int y = A.@@x; } }", "class A { static int z; static class B { int y = A.z; } }"),
    ("class A { static class @@B { static int c; B() { } B(int x) { this(); } } int y = A.B.c; java.util.function.Supplier<B> s = B::new; B[] b = new B[1]; }",
     "class A { static class z { static int c; z() { } z(int x) { this(); } } int y = A.z.c; java.util.function.Supplier<z> s = z::new; z[] b = new z[1]; }"),
    ("class A { <T extends Comparable<T>> @@T f(T a) { T b = a; return b; } }", "class A { <z extends Comparable<z>> z f(z a) { z b = a; return b; } }"),
    ("class A { static int f(int x) { return x; } java.util.function.IntUnaryOperator g = A::@@f; int y = f(1); }",
     "class A { static int z(int x) { return x; } java.util.function.IntUnaryOperator g = A::z; int y = z(1); }"),
    # B connects A and I, which know nothing of each other.
    ("interface I { int f(); } class A { public int f() { return 1; } } class B extends A implements I { } class C { int g(I i) { return i.@@f(); } I i = () -> 3; }",
     "interface I { int z(); } class A { public int z() { return 1; } } class B extends A implements I { } class C { int g(I i) { return i.z(); } I i = () -> 3; }"),
    ("interface I { int x(); } record P(int @@x) implements I { P { x = 1; } int f(I i) { return i.x() + this.x; } }",
     "interface I { int z(); } record P(int z) implements I { P { z = 1; } int f(I i) { return i.z() + this.z; } }"),
    ("record P(int x) { P(int x) { this.x = x; } public int @@x() { return x; } }", "record P(int z) { P(int z) { this.z = z; } public int z() { return z; } }"),
    ("enum E { @@R, B; int f(E e) { switch (e) { case R: return 1; } return switch (e) { case R -> 3; default -> E.R.ordinal(); }; } }",
     "enum E { z, B; int f(E e) { switch (e) { case z: return 1; } return switch (e) { case z -> 3; default -> E.z.ordinal(); }; } }"),
    ("class A { int f(Object o) { return switch (o) { case Integer @@i when i > 3 -> i; default -> 0; }; } }",
     "class A { int f(Object o) { return switch (o) { case Integer z when z > 3 -> z; default -> 0; }; } }"),
    ("class A { void f() { o: for (;;) { for (;;) { if (this == null) break @@o; continue o; } } } }",
     "class A { void f() { z: for (;;) { for (;;) { if (this == null) break z; continue z; } } } }"),
    # Broken programs
    ("class A { int f(int @@x) { g(x; return x; } int g(int x) { return x; } }", "class A { int f(int z) { g(z; return z; } int g(int x) { return x; } }"),
    ("class A { int f(int x) { return @@f(\"a\") + y; } }", "class A { int z(int x) { return z(\"a\") + y; } }"),
    ("class A { int x; static int f() { return @@x; } }", "class A { int z; static int f() { return z; } }"),
])
def test_rename(client, before, after):
    client.open(before)
    assert apply_edits(client.text, rename_here(client, "z")) == after


@pytest.mark.parametrize("text,name,message", [
    ("class A { int f(String s) { return s.@@length(); } }", "x", "'length' belongs to the Java library and can't be renamed"),
    ("class A implements Comparable<A> { public int @@compareTo(A a) { return 0; } }", "x", "'compareTo' overrides a method of the Java library and can't be renamed"),
    ("class A { public static void @@main(String[] args) { } }", "x", "'main' is where the program starts and can't be renamed"),
    ("class A { int f() { return @@y; } }", "x", "There is no name here that is declared in this file"),
    ("class A { int @@y; }", "1x", "'1x' is not a valid name"),
    ("class A { int @@y; }", "class", "'class' is not a valid name"),
    ("class A { int @@y; int x; }", "x", "Renaming 'y' to 'x' would cause an error in line 1: Duplicate field A.x"),
    ("class A { int x;\nint f(int @@y) { return x + y; } }", "x", "Renaming 'y' to 'x' would change what the program means in line 2"),
    ("class A { int @@y;\nint f(int x) { return x + y; } }", "x", "Renaming 'y' to 'x' would change what the program means in line 2"),
    ("class A { int @@f(int x) { return 1; }\nint g(long x) { return 2; }\nint z = g(3); }", "g", "Renaming 'f' to 'g' would change what the program means in line 3"),
    ("class A { public String @@f() { return null; } }", "toString", "Renaming 'f' to 'toString' would override a method of the Java library"),
    ("class A { void f() { } } class B extends A { void @@g() { } }", "f", "Renaming 'g' to 'f' would make it override another method"),
    ("class A { int f(int @@y) { g(z -> y); return y; } }", "x", "Fix the errors first: it is unclear what 'y' in line 1 refers to"),
])
def test_rename_is_refused(client, text, name, message):
    client.open(text)
    assert rename_here(client, name) == message


def test_prepare_rename(client):
    client.open("class A { int size; int f() { return si@@ze; } }")
    assert client.at("prepareRename") == {"range": {"start": {"line": 0, "character": 37}, "end": {"line": 0, "character": 41}}, "placeholder": "size"}


def test_renaming_at_random_never_changes_the_errors(client):
    random = Random(1)

    def errors(text):
        client.open(text)
        return sorted((d["code"], d["range"]["start"]["line"]) for d in client.diagnostics() if d["severity"] == 1)

    renamed = 0
    for case in completion_cases():
        text = case.values[3].replace("@@", "")
        before = errors(text)
        names = list(re.finditer(r"\b[a-zA-Z]\w*\b", text))
        for new_name in ("fresh", random.choice(names).group(), random.choice(names).group()):
            client.position = position(text, random.choice(names).start())
            client.text = text
            result = rename_here(client, new_name)
            if isinstance(result, str): continue
            assert errors(apply_edits(text, result)) == before
            errors(text)
            renamed += 1
    assert renamed > 10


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
