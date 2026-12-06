"""Tests of the Python reference check (PROJ-11 AC-18, AC-21): rules, limitation codes, protocol."""

from __future__ import annotations

import ast
import json
import os
import sqlite3
import subprocess
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

import check  # noqa: E402

PROTOCOL = "https://open-fitness-framework.org/ofe/check-protocol/v1"


def content(path: Path) -> dict:
    return {"digestKind": "content", "path": str(path)}


def write(tmp_path: Path, name: str, text: str | bytes) -> Path:
    path = tmp_path / name
    if isinstance(text, bytes):
        path.write_bytes(text)
    else:
        path.write_bytes(text.encode("utf-8"))
    return path


def geopackage(
    path: Path,
    rows: list[tuple],
    columns: str = "fid INTEGER PRIMARY KEY, height REAL, use TEXT, geom BLOB",
    tables: int = 1,
    data_type: str = "features",
) -> Path:
    connection = sqlite3.connect(path)
    connection.execute("PRAGMA application_id = 1196444487")  # GPKG
    connection.execute(
        "CREATE TABLE gpkg_contents (table_name TEXT PRIMARY KEY, data_type TEXT NOT NULL)"
    )
    connection.execute(
        "CREATE TABLE gpkg_geometry_columns (table_name TEXT, column_name TEXT)"
    )
    for t in range(tables):
        name = "buildings" if t == 0 else f"other{t}"
        connection.execute(f"CREATE TABLE {name} ({columns})")
        connection.execute("INSERT INTO gpkg_contents VALUES (?, ?)", (name, data_type))
        connection.execute("INSERT INTO gpkg_geometry_columns VALUES (?, 'geom')", (name,))
    placeholders = ",".join("?" * len(rows[0])) if rows else ""
    for row in rows:
        connection.execute(f"INSERT INTO buildings VALUES ({placeholders})", row)
    connection.commit()
    connection.close()
    return path


def measurement(response: dict) -> tuple:
    result = response["result"]
    value = result.get("value", {}).get("value")
    return (
        result["executionStatus"],
        value,
        response.get("details"),
        [line.split(":")[0] for line in response.get("limitations", [])],
    )


# ------------------------------------------------------------------------------------------ CSV


def test_csv_ratio_and_details(tmp_path):
    path = write(tmp_path, "b.csv", "fid,height\n1,10\n2,\n3,0\n")
    assert measurement(check.assess(content(path), "height")) == (
        "completed",
        "0.666666666666",
        {"eligibleRecords": "3", "presentRecords": "2"},
        [],
    )


def test_csv_1000_records_987_present(tmp_path):
    lines = ["fid,height"] + [f"{i},{'' if i < 13 else '1.5'}" for i in range(1000)]
    path = write(tmp_path, "b.csv", "\n".join(lines) + "\n")
    status, value, details, _ = measurement(check.assess(content(path), "height"))
    assert (status, value) == ("completed", "0.987")
    assert details == {"eligibleRecords": "1000", "presentRecords": "987"}


@pytest.mark.parametrize(
    ("values", "expected"),
    [(["1", "2"], "1"), (["", ""], "0"), (["x", ""], "0.5")],
)
def test_csv_value_without_trailing_zeros(tmp_path, values, expected):
    path = write(tmp_path, "b.csv", "a\n" + "\n".join(f'"{v}"' for v in values) + "\n")
    assert measurement(check.assess(content(path), "a"))[1] == expected


def test_present_values_include_whitespace_zero_false_null_na(tmp_path):
    path = write(tmp_path, "b.csv", 'a,b\n" ",1\n0,1\nfalse,1\nNULL,1\nNA,1\n"",1\n')
    assert measurement(check.assess(content(path), "a"))[2] == {
        "eligibleRecords": "6",
        "presentRecords": "5",
    }


def test_bom_crlf_and_quoted_newlines(tmp_path):
    path = write(tmp_path, "b.csv", '﻿a,b\r\n"x\ny",1\r\n,2\r\n')
    assert measurement(check.assess(content(path), "a"))[2] == {
        "eligibleRecords": "2",
        "presentRecords": "1",
    }


def test_zero_records_is_inconclusive(tmp_path):
    path = write(tmp_path, "b.csv", "fid,height\n")
    assert measurement(check.assess(content(path), "height")) == (
        "inconclusive",
        None,
        {"eligibleRecords": "0", "presentRecords": "0"},
        [],
    )


def test_attribute_matched_case_sensitively(tmp_path):
    path = write(tmp_path, "b.csv", "fid,Height\n1,2\n")
    assert measurement(check.assess(content(path), "height")) == (
        "error",
        None,
        None,
        ["ATTRIBUTE_NOT_FOUND"],
    )


@pytest.mark.parametrize(
    "text",
    [
        "a,b\n1\n",  # too few fields
        "a,b\n1,2,3\n",  # too many fields
        "a,a\n1,2\n",  # duplicate header
        "",  # no header
        "\na\n",  # empty first line
        'a,b\n"x,1\n',  # unclosed quote
        'a,b\n"x"y,1\n',  # text after a closing quote
        "a,b\n1,2\n\n",  # an empty line is a row with one field
    ],
)
def test_unreadable_csv(tmp_path, text):
    path = write(tmp_path, "b.csv", text)
    assert measurement(check.assess(content(path), "a")) == (
        "error",
        None,
        None,
        ["UNREADABLE_DATASET"],
    )


def test_empty_line_in_one_column_file_is_a_missing_value(tmp_path):
    path = write(tmp_path, "b.csv", "a\n1\n\n2\n")
    assert measurement(check.assess(content(path), "a"))[2] == {
        "eligibleRecords": "3",
        "presentRecords": "2",
    }


def test_not_utf8_is_unsupported_format(tmp_path):
    path = write(tmp_path, "b.bin", b"a,b\n\xff\xfe,1\n")
    assert measurement(check.assess(content(path), "a"))[3] == ["UNSUPPORTED_FORMAT"]


def test_directory_snapshot_is_unsupported(tmp_path):
    snapshot = {"digestKind": "manifest", "root": str(tmp_path), "files": []}
    assert measurement(check.assess(snapshot, "a")) == (
        "notExecuted",
        None,
        None,
        ["UNSUPPORTED_SNAPSHOT"],
    )
    assert measurement(check.assess(content(tmp_path), "a"))[3] == ["UNSUPPORTED_SNAPSHOT"]


def test_limitation_lines_are_the_java_lines():
    assert check.refused("UNREADABLE_DATASET")["limitations"] == [
        "UNREADABLE_DATASET: the file cannot be read as a CSV file or GeoPackage"
    ]


def test_ratio_truncates():
    assert check.ratio(2, 3) == "0.666666666666"
    assert check.ratio(1, 3) == "0.333333333333"
    assert check.ratio(999999999999999, 1000000000000000) == "0.999999999999"
    with pytest.raises(ValueError):
        check.ratio(2, 1)


# ----------------------------------------------------------------------------------- GeoPackage


def test_geopackage_null_and_empty_text_are_missing(tmp_path):
    path = geopackage(
        tmp_path / "b.gpkg",
        [(1, 10.0, "a", b"\x00"), (2, None, "", None), (3, 0.0, " ", b"")],
    )
    assert measurement(check.assess(content(path), "height"))[2] == {
        "eligibleRecords": "3",
        "presentRecords": "2",
    }
    assert measurement(check.assess(content(path), "use"))[2] == {
        "eligibleRecords": "3",
        "presentRecords": "2",
    }
    # the geometry column is only tested for NULL
    assert measurement(check.assess(content(path), "geom"))[2] == {
        "eligibleRecords": "3",
        "presentRecords": "2",
    }


def test_geopackage_blob_in_text_column_is_present(tmp_path):
    path = geopackage(tmp_path / "b.gpkg", [(1, 1.0, b"", None)])
    assert measurement(check.assess(content(path), "use"))[2]["presentRecords"] == "1"


def test_ambiguous_geopackage(tmp_path):
    path = geopackage(tmp_path / "b.gpkg", [(1, 1.0, "a", None)], tables=2)
    assert measurement(check.assess(content(path), "height")) == (
        "notExecuted",
        None,
        None,
        ["AMBIGUOUS_DATASET"],
    )
    tiles = geopackage(tmp_path / "t.gpkg", [(1, 1.0, "a", None)], data_type="tiles")
    assert measurement(check.assess(content(tiles), "height"))[3] == ["AMBIGUOUS_DATASET"]


def test_corrupt_geopackage_is_unreadable(tmp_path):
    path = geopackage(tmp_path / "b.gpkg", [(i, 1.0, "a", None) for i in range(200)])
    data = bytearray(path.read_bytes())
    data[100:] = b"\x13" * (len(data) - 100)
    path.write_bytes(bytes(data))
    assert measurement(check.assess(content(path), "height"))[3] == ["UNREADABLE_DATASET"]


def test_geopackage_cannot_attach(tmp_path):
    path = geopackage(tmp_path / "b.gpkg", [(1, 1.0, "a", None)])
    connection = sqlite3.connect(path)
    connection.execute(
        "CREATE VIEW sneaky AS SELECT * FROM pragma_database_list"
    )
    connection.commit()
    connection.close()
    status, value, _, _ = measurement(check.assess(content(path), "height"))
    assert (status, value) == ("completed", "1")


# ------------------------------------------------------------------------------------- protocol


def run(request: dict) -> subprocess.CompletedProcess:
    return subprocess.run(
        [str(ROOT / "check.py")],
        input=json.dumps(request).encode(),
        capture_output=True,
        env={"PATH": "/usr/local/bin:/usr/bin:/bin", "LANG": "C.UTF-8", "TZ": "UTC"},
        cwd=os.fspath(Path(request.get("outputDir", ROOT))),
        timeout=60,
        check=False,
    )


def test_protocol_round_trip(tmp_path):
    path = write(tmp_path, "b.csv", "a\n1\n\n")
    request = {
        "protocol": PROTOCOL,
        "check": {
            "id": "https://open-fitness-framework.org/ofe/checks/python-attribute-completeness",
            "version": "1.0.0",
        },
        "definition": json.loads((ROOT / "check.json").read_text())["definitions"][0],
        "definitionDocument": {},
        "parameters": {"attribute": "a"},
        "snapshot": content(path),
        "outputDir": str(tmp_path),
        "deadline": "2026-12-06T10:00:00Z",
    }
    finished = run(request)
    assert finished.returncode == 0, finished.stderr
    response = json.loads(finished.stdout)
    assert response["protocol"] == PROTOCOL
    assert measurement(response) == (
        "completed",
        "0.5",
        {"eligibleRecords": "2", "presentRecords": "1"},
        [],
    )


def test_other_protocol_exits_non_zero(tmp_path):
    finished = run({"protocol": "urn:other", "outputDir": str(tmp_path)})
    assert finished.returncode != 0
    assert finished.stdout == b""


def test_declaration_and_definition_digest():
    import hashlib

    declaration = json.loads((ROOT / "check.json").read_text())
    assert declaration["id"] == (
        "https://open-fitness-framework.org/ofe/checks/python-attribute-completeness"
    )
    assert declaration["protocol"] == PROTOCOL
    digest = hashlib.sha256(
        (ROOT / "definitions" / "attribute-completeness-1.0.json").read_bytes()
    ).hexdigest()
    assert declaration["definitions"][0]["digest"]["value"] == digest
    assert os.access(ROOT / "check.py", os.X_OK)


def test_standard_library_only():
    tree = ast.parse((ROOT / "check.py").read_text())
    modules = set()
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            modules.update(alias.name.split(".")[0] for alias in node.names)
        elif isinstance(node, ast.ImportFrom) and node.module:
            modules.add(node.module.split(".")[0])
    assert modules <= set(sys.stdlib_module_names) | {"__future__"}
