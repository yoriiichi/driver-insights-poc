from parse import extract

WEIGHT_SQL = """
SELECT p.product_id,
       p.product_name,
       CASE WHEN p.weight_kg > 25 THEN 'heavy' ELSE 'light' END AS weight_class
FROM datalayer.product_dim p
"""

HIVE_SQL = """
SELECT d.product_id,
       CASE
         WHEN d.return_rate > 0.15 AND d.avg_rating < 3 THEN 'fragile'
         WHEN d.return_rate > 0.05 THEN 'watch'
         ELSE 'stable'
       END AS fragility_class
FROM dw.driver_metrics d
JOIN dw.product_dim p ON d.product_id = p.product_id
"""


def test_extracts_weight_rule():
    out = extract(WEIGHT_SQL, "postgres")
    assert out["parse_status"] == "ok"
    assert out["source_tables"] == ["datalayer.product_dim"]
    rule = out["rules"][0]
    assert rule["driver_key"] == "weight_class"
    assert rule["input_columns"] == ["weight_kg"]
    assert rule["branches"][0]["then"] == "heavy"
    assert rule["branches"][-1] == {"when": "otherwise", "then": "light"}
    assert "weight_kg" in rule["english_draft"] and "heavy" in rule["english_draft"]


def test_hive_multibranch_and_joins():
    out = extract(HIVE_SQL, "hive")
    rule = out["rules"][0]
    assert rule["driver_key"] == "fragility_class"
    assert len(rule["branches"]) == 3
    assert set(rule["input_columns"]) == {"return_rate", "avg_rating"}
    assert any("JOIN" in j for j in out["joins"])


def test_unparsable_sql_fails_soft():
    out = extract("SELEC broken FRM", "postgres")
    assert out["parse_status"] == "failed"
    assert out["rules"] == []


def test_no_case_logic_warns():
    out = extract("SELECT product_id FROM datalayer.product_dim", "postgres")
    assert out["parse_status"] == "ok"
    assert out["rules"] == []
    assert out["warnings"]


def test_branch_conditions_are_unqualified():
    out = extract(WEIGHT_SQL, "postgres")
    assert out["rules"][0]["branches"][0]["when"] == "weight_kg > 25"
