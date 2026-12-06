# Python attribute completeness (reference external check)

The reference external check of the OFF Engine (PROJ-11): attribute completeness
(`https://open-fitness-framework.org/defs/attribute-completeness/1.0`) under the external check
protocol v1, with exactly the rules and limitation codes of the built-in Java check (PROJ-9), for
single-file CSV and GeoPackage snapshots. At runtime it needs Python ≥ 3.12 and only the standard
library (`csv`, `sqlite3` opened read-only, `decimal`).

- `check.json`: the declaration (check id
  `https://open-fitness-framework.org/ofe/checks/python-attribute-completeness`, protocol v1, the
  definition, command `./check.py`)
- `definitions/`: the exact bytes of the definition document
- `check.py`: the check (reads one request on stdin, writes one response on stdout)
- `tests/`: pytest

The image ships it at `/opt/ofe/checks/python-attribute-completeness`, not registered by default.
To use it instead of the Java check:

```
ofe assess --external-checks-dir /opt/ofe/checks \
  --checks-disable https://open-fitness-framework.org/ofe/checks/attribute-completeness …
```

Run the tests: `uv run --locked pytest`.
