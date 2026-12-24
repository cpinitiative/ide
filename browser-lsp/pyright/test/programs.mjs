/** Programs for comparing servers. `|` marks the cursor. */

export const programs = {
	empty: '|',

	heapq: `import heapq
from collections import defaultdict

def dijkstra(adj, src, n):
    dist = [float("inf")] * n
    dist[src] = 0
    pq = [(0, src)]
    while pq:
        d, u = heapq.|heappop(pq)
        if d > dist[u]:
            continue
        for v, w in adj[u]:
            if d + w < dist[v]:
                dist[v] = d + w
                heapq.heappush(pq, (dist[v], v))
    return dist

n, m = map(int, input().split())
adj = defaultdict(list)
for _ in range(m):
    a, b, w = map(int, input().split())
    adj[a - 1].append((b - 1, w))
print(*dijkstra(adj, 0, n))
`,

	bisect: `from bisect import bisect_left, insort
a = sorted(map(int, input().split()))
insort(a, 5)
print(bisect_left(a, |3))
`,

	itertools: `import itertools
for p in itertools.permutations(range(4)):
    print(p.|count(1), p[0])
total = list(itertools.accumulate([1, 2, 3], initial=0))
`,

	functoolsCache: `import functools, sys
sys.setrecursionlimit(10**6)

@functools.cache
def fib(n: int) -> int:
    return n if n < 2 else fib(n - 1) + fib(n - 2)

print(fib(|50), fib.cache_info().hits)
`,

	setrecursionlimit: `import sys
sys.setrec|ursionlimit(1 << 25)
input = sys.stdin.readline
`,

	memberCompletion: `from collections import deque
q = deque([1, 2, 3])
q.|
`,

	stringMethods: `s = input().strip()
s.sp|
`,

	autoImport: `import collections
x = defaultd|
`,

	keyword: `def f():
    ret|
`,

	importStatement: `import hea|
`,

	fromImport: `from collections import Orde|
`,

	missingModules: `import numpy as np
from sortedcontainers import SortedList
import numba
sl = SortedList([1, 2])
sl.|add(3)
print(np.array([1]))
`,

	typeErrors: `def add(a: int, b: int) -> int:
    return str(a + b)

x: list[int] = ["a", 1]
add("1", |2)
add(1)
y = None
y.append(3)
undefined_name + 1
`,

	optionalMember: `import re
m = re.match(r"(\\d+)", input())
print(m.group(1|))
`,

	possiblyUnbound: `for i in range(int(input())):
    last = i
print(las|t)
del last
`,

	classes: `from dataclasses import dataclass, field

@dataclass(order=True)
class Edge:
    w: int
    u: int = field(compare=False)
    v: int = field(compare=False)

class DSU:
    """Disjoint sets."""
    def __init__(self, n: int):
        self.p = [-1] * n

    def find(self, x: int) -> int:
        """Finds the representative."""
        while self.p[x] >= 0:
            x = self.p[x]
        return x

    def unite(self, a: int, b: int) -> bool:
        a, b = self.fi|nd(a), self.find(b)
        if a == b:
            return False
        self.p[a] = b
        return True

d = DSU(5)
for e in sorted([Edge(1, 2, 3)]):
    d.unite(e.u, e.v)
`,

	fastInput: `import os, sys
from io import BytesIO, IOBase

class FastIO(IOBase):
    newlines = 0

    def __init__(self, file):
        self._fd = file.fileno()
        self.buffer = BytesIO()
        self.writable = "x" in file.mode or "r" not in file.mode
        self.write = self.buffer.wri|te if self.writable else None

    def read(self):
        while True:
            b = os.read(self._fd, max(os.fstat(self._fd).st_size, 8192))
            if not b:
                break
            ptr = self.buffer.tell()
            self.buffer.seek(0, 2), self.buffer.write(b), self.buffer.seek(ptr)
        return self.buffer.read()

sys.stdin = FastIO(sys.stdin)
`,

	unclosedParen: `import math
def f(x):
    return math.gcd(x, (3
print(f(2)|)
`,

	badIndent: `def f():
    x = 1
      y = 2
  return x|
`,

	garbage: `def ]]( for while = 3 $$ ?? |
class : (((
"""unterminated
`,

	cppHabits: `int n = 5;
for (int i = 0; i < n; i++) {
    cin >> x|;
}
`,

	python2: `n = raw_input()
print n|
xrange(5)
`,

	matchStatement: `def f(cmd: str | list[int]):
    match cmd:
        case "push" | "pop":
            return cmd.up|per()
        case [x, *rest]:
            return x + len(rest)
`,

	numericLibraries: `import math, random
from fractions import Fraction
from decimal import Decimal, getcontext
getcontext().prec = 50
print(math.isqrt(10), Fraction(1, 3).lim|it_denominator(10), Decimal(2).sqrt(), pow(3, -1, 7))
random.seed(1)
`,

	counter: `from collections import Counter
c = Counter(input())
for k, v in c.most_common(|2):
    print(k, v)
`,

	comprehension: `grid = [list(input()) for _ in range(int(input()))]
flat = {(i, j): ch for i, row in enumerate(grid) for j, ch in enumerate(row)}
print(max(flat, key=lambda k: fl|at[k]))
`,

	threads: `import threading, sys
threading.stack_size(1 << 27)
def main() -> None:
    print("ok")
t = threading.Thread(target=ma|in)
t.start(); t.join()
`,

	unicode: `# 日本語 𝒳
s = "𝒳é"; s.up|per()
`,

	newSyntax: `type Pair[T] = tuple[T, T]
def first[T](p: Pair[T]) -> T:
    return p[0|]
print(f"{first((1, 2))=!r:>{10}}")
`
};
