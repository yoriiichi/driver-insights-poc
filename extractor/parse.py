"""SQL -> canonical rule extraction using sqlglot.

Parses classification queries (CASE expressions) into structured rule objects
that the Java app can turn into English, grounded SQL, and provenance.
"""
from __future__ import annotations

from typing import Any

import sqlglot
from sqlglot import exp

SUPPORTED_DIALECTS = {"postgres", "hive", "spark", "tsql", "mysql", "ansi"}


def _sql(node: exp.Expression | None, dialect: str) -> str:
    return node.sql(dialect=dialect) if node is not None else ""


def _unqualified_sql(node: exp.Expression | None, dialect: str) -> str:
    """Serialize a condition with table aliases stripped from columns, so the
    condition can be re-embedded in gateway-built SQL without dead aliases
    (e.g. 'p.weight_kg > 25' -> 'weight_kg > 25')."""
    if node is None:
        return ""
    clone = node.copy()
    for col in clone.find_all(exp.Column):
        col.set("table", None)
    return clone.sql(dialect=dialect)


def _tables(tree: exp.Expression, dialect: str) -> list[str]:
    seen: list[str] = []
    for t in tree.find_all(exp.Table):
        name = ".".join(p.name for p in [t.args.get("catalog"), t.args.get("db"), t.this] if p)
        if name and name not in seen:
            seen.append(name)
    return seen


def _columns_in(node: exp.Expression) -> list[str]:
    cols: list[str] = []
    for c in node.find_all(exp.Column):
        n = c.name
        if n and n not in cols:
            cols.append(n)
    return cols


def _case_rules(tree: exp.Expression, dialect: str, tables: list[str]) -> list[dict[str, Any]]:
    rules = []
    for select in tree.find_all(exp.Select):
        for projection in select.expressions:
            alias = None
            node = projection
            if isinstance(projection, exp.Alias):
                alias = projection.alias
                node = projection.this
            case = node if isinstance(node, exp.Case) else node.find(exp.Case) if node else None
            if case is None:
                continue
            branches = []
            input_columns: list[str] = []
            for when in case.args.get("ifs", []):
                cond = when.this
                then = when.args.get("true")
                for col in _columns_in(cond):
                    if col not in input_columns:
                        input_columns.append(col)
                branches.append({
                    "when": _unqualified_sql(cond, dialect),
                    "then": _sql(then, dialect).strip("'\""),
                })
            default = case.args.get("default")
            if default is not None:
                branches.append({"when": "otherwise", "then": _sql(default, dialect).strip("'\"")})
            rules.append({
                "driver_key": alias or (input_columns[0] + "_class" if input_columns else "unnamed_rule"),
                "kind": "case_mapping",
                "input_columns": input_columns,
                "source_tables": tables,
                "branches": branches,
            })
    return rules


def _joins(tree: exp.Expression, dialect: str) -> list[str]:
    out = []
    for j in tree.find_all(exp.Join):
        on = j.args.get("on")
        table = j.this
        out.append(f"JOIN {_sql(table, dialect)}" + (f" ON {_sql(on, dialect)}" if on is not None else ""))
    return out


def english_for(rule: dict[str, Any]) -> str:
    """Deterministic plain-English draft. No LLM, no room for hallucination."""
    src = ", ".join(rule["source_tables"]) or "the source data"
    col = ", ".join(rule["input_columns"]) or "the input value"
    parts = []
    for b in rule["branches"]:
        if b["when"] == "otherwise":
            parts.append(f"in all other cases it is '{b['then']}'")
        else:
            parts.append(f"when {b['when']} the value is '{b['then']}'")
    return (
        f"'{rule['driver_key']}' is calculated from column(s) {col} in {src}: "
        + "; ".join(parts) + "."
    )


def extract(raw_sql: str, dialect: str = "postgres") -> dict[str, Any]:
    dialect = dialect.lower() if dialect and dialect.lower() in SUPPORTED_DIALECTS else "postgres"
    read = None if dialect == "ansi" else dialect
    warnings: list[str] = []
    try:
        tree = sqlglot.parse_one(raw_sql, read=read)
    except sqlglot.errors.ParseError as e:
        return {"parse_status": "failed", "error": str(e), "rules": [], "warnings": []}

    tables = _tables(tree, dialect)
    rules = _case_rules(tree, dialect, tables)
    if not rules:
        warnings.append("no CASE-based classification logic found; stored for provenance only")
    for r in rules:
        r["english_draft"] = english_for(r)
    return {
        "parse_status": "ok",
        "dialect": dialect,
        "source_tables": tables,
        "joins": _joins(tree, dialect),
        "rules": rules,
        "warnings": warnings,
    }
