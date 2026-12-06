#!/usr/bin/env python3
"""Attribute completeness as an external OFE check (protocol v1, PROJ-11).

The reference external check of the OFF Engine: it implements the attribute completeness
definition (https://open-fitness-framework.org/defs/attribute-completeness/1.0) with exactly the
rules and limitation codes of the OFE's built-in Java check (PROJ-9), for single-file CSV and
GeoPackage snapshots. It reads one protocol v1 request on stdin and writes one response on stdout.
It uses only the Python standard library.

Rules (from the definition's interpretation):
- The format is detected from the content: a SQLite file with a GeoPackage application_id is a
  GeoPackage; any other valid UTF-8 file is CSV (RFC 4180, comma, header row, optional BOM).
- A value is missing if it is SQL NULL, an empty CSV field or an empty string; every other value is
  present. Every record is eligible.
- The value is presentRecords / eligibleRecords truncated to 12 decimal places, without trailing
  zeros; details carry both counts as integer strings; no records gives inconclusive.
"""

from __future__ import annotations

import codecs
import csv
import itertools
import json
import os
import sqlite3
import sys
import urllib.parse
from decimal import Decimal
from typing import Any, Iterator

PROTOCOL = "https://open-fitness-framework.org/ofe/check-protocol/v1"
UNITLESS = "http://qudt.org/vocab/unit/UNITLESS"
SCALE = 12

LIMITATIONS = {
    "UNSUPPORTED_SNAPSHOT": "the snapshot is a directory; this check reads single-file snapshots only",
    "UNSUPPORTED_FORMAT": "the file is neither a GeoPackage nor UTF-8 text (CSV)",
    "AMBIGUOUS_DATASET": (
        "the GeoPackage does not have exactly one features or attributes table in gpkg_contents"
    ),
    "UNREADABLE_DATASET": "the file cannot be read as a CSV file or GeoPackage",
    "ATTRIBUTE_NOT_FOUND": "the attribute is not a column of the dataset",
}

NOT_EXECUTED = {"UNSUPPORTED_SNAPSHOT", "UNSUPPORTED_FORMAT", "AMBIGUOUS_DATASET"}

SQLITE_HEADER = b"SQLite format 3\x00"
APPLICATION_ID_OFFSET = 68
GEOPACKAGE_IDS = {0x47504B47, 0x47503130, 0x47503131}  # GPKG, GP10, GP11

# The largest CSV field, as the Java reader's buffer (16 MiB characters).
MAX_FIELD = 16 * 1024 * 1024
CHUNK = 64 * 1024


class Refused(Exception):
    """The check stops with a limitation code."""

    def __init__(self, code: str) -> None:
        super().__init__(code)
        self.code = code


# ------------------------------------------------------------------------------------ detection


def detect(path: str) -> str:
    """Returns 'geopackage', 'csv' or 'unsupported' from the content, never from the name."""
    with open(path, "rb") as stream:
        header = stream.read(APPLICATION_ID_OFFSET + 4)
    if len(header) == APPLICATION_ID_OFFSET + 4 and header.startswith(SQLITE_HEADER):
        application_id = int.from_bytes(
            header[APPLICATION_ID_OFFSET : APPLICATION_ID_OFFSET + 4], "big"
        )
        if application_id in GEOPACKAGE_IDS:
            return "geopackage"
    return "csv" if is_utf8(path) else "unsupported"


def is_utf8(path: str) -> bool:
    decoder = codecs.getincrementaldecoder("utf-8")("strict")
    try:
        with open(path, "rb") as stream:
            while chunk := stream.read(CHUNK):
                decoder.decode(chunk)
        decoder.decode(b"", final=True)
    except UnicodeDecodeError:
        return False
    return True


# ------------------------------------------------------------------------------------------ CSV


class CsvDataset:
    """A CSV file read by RFC 4180: one header row, every row with as many fields as the header."""

    def __init__(self, path: str) -> None:
        self._file = open(path, encoding="utf-8", errors="strict", newline="")
        try:
            self._rows = csv.reader(
                _without_bom(self._file),
                delimiter=",",
                quotechar='"',
                doublequote=True,
                skipinitialspace=False,
                strict=True,
            )
            header = self._next()
            if header is None or header == [""]:
                raise Refused("UNREADABLE_DATASET")
            if len(set(header)) != len(header):
                raise Refused("UNREADABLE_DATASET")
            self.columns = header
        except BaseException:
            self._file.close()
            raise

    def _next(self) -> list[str] | None:
        try:
            row = next(self._rows)
        except StopIteration:
            return None
        except (csv.Error, UnicodeDecodeError, ValueError) as error:
            raise Refused("UNREADABLE_DATASET") from error
        # an empty line is a row with one empty field
        return row if row else [""]

    def values(self, column: int) -> Iterator[Any]:
        while (row := self._next()) is not None:
            if len(row) != len(self.columns):
                raise Refused("UNREADABLE_DATASET")
            field = row[column]
            yield None if field == "" else field

    def close(self) -> None:
        self._file.close()


def _without_bom(lines: Iterator[str]) -> Iterator[str]:
    iterator = iter(lines)
    first = next(iterator, None)
    if first is None:
        return iter(())
    if first.startswith("﻿"):
        first = first[1:]
    return itertools.chain([first], iterator)


# ----------------------------------------------------------------------------------- GeoPackage


def _quote(identifier: str) -> str:
    return '"' + identifier.replace('"', '""') + '"'


def file_uri(path: str) -> str:
    """An SQLite URI filename, read-only and immutable, percent-encoded as the Java check does."""
    absolute = os.path.abspath(path).replace("\\", "/")
    encoded = urllib.parse.quote(absolute, safe="/:-._~")
    if not encoded.startswith("/"):
        encoded = "/" + encoded
    return "file:" + encoded + "?mode=ro&immutable=1"


class GeoPackageDataset:
    """The single features or attributes table of a GeoPackage, opened read-only."""

    def __init__(self, path: str) -> None:
        try:
            self._connection = sqlite3.connect(file_uri(path), uri=True)
        except Exception as error:  # noqa: BLE001 - any failure to open is unreadable
            raise Refused("UNREADABLE_DATASET") from error
        try:
            self._open()
        except Refused:
            self._connection.close()
            raise
        except Exception as error:  # noqa: BLE001
            self._connection.close()
            raise Refused("UNREADABLE_DATASET") from error

    def _open(self) -> None:
        connection = self._connection
        # no attached databases, no SQL from the schema with side effects, nothing written;
        # extension loading stays off (Python never enables it)
        connection.setlimit(sqlite3.SQLITE_LIMIT_ATTACHED, 0)
        connection.execute("PRAGMA trusted_schema = OFF")
        connection.execute("PRAGMA query_only = ON")
        table = self._dataset_table()
        if table is None:
            raise Refused("AMBIGUOUS_DATASET")
        if not self._is_table(table):
            raise Refused("UNREADABLE_DATASET")
        geometry = self._geometry_columns(table)
        columns: list[str] = []
        opaque: list[bool] = []
        for name, declared in connection.execute(
            "SELECT name, type FROM pragma_table_info(?) ORDER BY cid", (table,)
        ):
            columns.append(name)
            opaque.append(
                name in geometry
                or (declared is not None and declared.strip().upper() == "BLOB")
            )
        if not columns or len(set(columns)) != len(columns):
            raise Refused("UNREADABLE_DATASET")
        parts = ["rowid"]
        for name, is_opaque in zip(columns, opaque):
            quoted = _quote(name)
            # binary values are never read: a blob counts as present, a geometry or BLOB column
            # is only tested for NULL
            parts.append(
                f"({quoted} IS NULL)"
                if is_opaque
                else f"CASE typeof({quoted}) WHEN 'blob' THEN 1 ELSE {quoted} END"
            )
        sql = "SELECT " + ", ".join(parts) + " FROM " + _quote(table) + " ORDER BY rowid"
        # text arrives as bytes: never decoded, an empty text is b""
        connection.text_factory = bytes
        self._rows = connection.execute(sql)
        self._opaque = opaque
        self.columns = columns

    def _dataset_table(self) -> str | None:
        exists = self._connection.execute(
            "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = 'gpkg_contents'"
        ).fetchone()
        if not exists or exists[0] == 0:
            return None
        tables = [
            row[0]
            for row in self._connection.execute(
                "SELECT table_name FROM gpkg_contents WHERE data_type IN ('features', 'attributes')"
            )
        ]
        return tables[0] if len(tables) == 1 else None

    def _is_table(self, name: str) -> bool:
        row = self._connection.execute(
            "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = ?", (name,)
        ).fetchone()
        return bool(row) and row[0] == 1

    def _geometry_columns(self, table: str) -> set[str]:
        if not self._is_table("gpkg_geometry_columns"):
            return set()
        return {
            row[0]
            for row in self._connection.execute(
                "SELECT column_name FROM gpkg_geometry_columns WHERE table_name = ?", (table,)
            )
            if row[0] is not None
        }

    def values(self, column: int) -> Iterator[Any]:
        is_opaque = self._opaque[column]
        try:
            for row in self._rows:
                value = row[column + 1]
                if is_opaque:
                    yield None if value == 1 else True
                elif value is None or value == b"":
                    yield None
                else:
                    yield value
        except sqlite3.Error as error:
            raise Refused("UNREADABLE_DATASET") from error

    def close(self) -> None:
        self._connection.close()


# ------------------------------------------------------------------------------------ the check


def open_dataset(path: str) -> CsvDataset | GeoPackageDataset:
    if not os.path.isfile(path):
        raise Refused("UNSUPPORTED_SNAPSHOT")
    try:
        kind = detect(path)
    except OSError as error:
        raise Refused("UNREADABLE_DATASET") from error
    if kind == "geopackage":
        return GeoPackageDataset(path)
    if kind == "csv":
        try:
            return CsvDataset(path)
        except OSError as error:
            raise Refused("UNREADABLE_DATASET") from error
    raise Refused("UNSUPPORTED_FORMAT")


def ratio(present: int, eligible: int) -> str:
    """present / eligible truncated to 12 decimal places, without trailing zeros."""
    if eligible <= 0 or present < 0 or present > eligible:
        raise ValueError("not a valid ratio")
    scaled = present * 10**SCALE // eligible
    value = Decimal(scaled).scaleb(-SCALE)
    if value == 0:
        return "0"
    return format(value.normalize(), "f")


def refused(code: str) -> dict[str, Any]:
    status = "notExecuted" if code in NOT_EXECUTED else "error"
    return {
        "protocol": PROTOCOL,
        "result": {"kind": "measurement", "executionStatus": status},
        "limitations": [code + ": " + LIMITATIONS[code]],
    }


def assess(snapshot: dict[str, Any], attribute: str) -> dict[str, Any]:
    """The response for one snapshot and attribute."""
    if snapshot.get("digestKind") != "content":
        return refused("UNSUPPORTED_SNAPSHOT")
    try:
        dataset = open_dataset(snapshot["path"])
    except Refused as stop:
        return refused(stop.code)
    eligible = 0
    present = 0
    try:
        try:
            column = dataset.columns.index(attribute)
        except ValueError:
            return refused("ATTRIBUTE_NOT_FOUND")
        for value in dataset.values(column):
            eligible += 1
            if value is not None:
                present += 1
    except Refused as stop:
        return refused(stop.code)
    finally:
        dataset.close()
    details = {"eligibleRecords": str(eligible), "presentRecords": str(present)}
    if eligible == 0:
        return {
            "protocol": PROTOCOL,
            "result": {"kind": "measurement", "executionStatus": "inconclusive"},
            "details": details,
        }
    return {
        "protocol": PROTOCOL,
        "result": {
            "kind": "measurement",
            "executionStatus": "completed",
            "value": {"type": "decimal", "value": ratio(present, eligible), "unit": UNITLESS},
        },
        "details": details,
    }


def handle(request: dict[str, Any]) -> dict[str, Any]:
    if request.get("protocol") != PROTOCOL:
        raise ValueError("the request is not protocol v1")
    attribute = request.get("parameters", {}).get("attribute")
    if not isinstance(attribute, str):
        raise ValueError("the attribute parameter is not a string")
    snapshot = request.get("snapshot")
    if not isinstance(snapshot, dict):
        raise ValueError("the request has no snapshot")
    return assess(snapshot, attribute)


def main() -> int:
    csv.field_size_limit(MAX_FIELD)
    try:
        request = json.loads(sys.stdin.buffer.read().decode("utf-8"))
        if not isinstance(request, dict):
            raise ValueError("the request is not a JSON object")
        response = handle(request)
    except Exception as error:  # noqa: BLE001 - any failure is CHECK_FAILED, cause on stderr
        print(f"python-attribute-completeness: {type(error).__name__}", file=sys.stderr)
        return 1
    sys.stdout.buffer.write(json.dumps(response, separators=(",", ":")).encode("utf-8"))
    sys.stdout.buffer.flush()
    return 0


if __name__ == "__main__":
    sys.exit(main())
