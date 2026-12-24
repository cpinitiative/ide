"""Reduces CPython's standard library to declarations and docstrings.

pyright takes signatures from typeshed, but typeshed has no documentation: hover texts such as
heapq.heappush's come from the docstrings of the installed library. Usage:

    python3 strip-stdlib.py <cpython>/Lib <output directory>
"""

import ast
import pathlib
import sys

# What contest programs plausibly import, plus the pure-Python twins that document modules
# written in C (_pyio for io, _pydecimal for decimal, ...). All of the library would be 700 KiB
# compressed, more than the type checker itself.
MODULES = """
    _collections_abc _pydatetime _pydecimal _pyio abc argparse bisect calendar collections
    contextlib copy csv dataclasses datetime decimal enum fractions functools genericpath graphlib
    heapq io json keyword numbers operator os posixpath pprint queue random re reprlib statistics
    string struct textwrap threading timeit traceback types typing weakref
""".split()


def strip_function(node):
    docstring = ast.get_docstring(node, clean=False)
    node.body = node.body[:1] if docstring is not None else [ast.Expr(ast.Constant(...))]
    return node


def strip_block(body):
    kept = []
    for index, node in enumerate(body):
        match node:
            case ast.FunctionDef() | ast.AsyncFunctionDef():
                kept.append(strip_function(node))
            case ast.ClassDef():
                node.body = strip_block(node.body) or [ast.Pass()]
                kept.append(node)
            case ast.Import() | ast.ImportFrom():
                kept.append(node)
            case ast.Assign(targets=[ast.Name(id="__all__")]) | ast.AugAssign(target=ast.Name(id="__all__")):
                kept.append(node)
            case ast.Assign(value=value):
                # "name = other_name" makes an alias whose documentation can be followed.
                # Any other value only matters as "something is assigned here".
                if not isinstance(value, (ast.Name, ast.Attribute, ast.Call)):
                    node.value = ast.Constant(...)
                kept.append(node)
            case ast.AnnAssign():
                node.value = None
                kept.append(node)
            case ast.If() | ast.Try():
                for field in ("body", "orelse", "finalbody"):
                    if hasattr(node, field):
                        setattr(node, field, strip_block(getattr(node, field)))
                node.body = node.body or [ast.Pass()]
                for handler in getattr(node, "handlers", []):
                    handler.body = strip_block(handler.body) or [ast.Pass()]
                kept.append(node)
            case ast.Expr(value=ast.Constant(value=str())) if index == 0:
                kept.append(node)
    return kept


def main(source, target):
    for module in MODULES:
        package = source / module
        for path in sorted(package.rglob("*.py")) if package.is_dir() else [source / f"{module}.py"]:
            tree = ast.parse(path.read_bytes())
            tree.body = strip_block(tree.body)
            output = target / path.relative_to(source)
            output.parent.mkdir(parents=True, exist_ok=True)
            output.write_text(ast.unparse(tree) + "\n", encoding="utf-8")


main(pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2]))
