"""Generates the sample Excel workbook and dictionary doc used by the POC demo."""
from openpyxl import Workbook
from pathlib import Path

samples = Path(__file__).resolve().parent.parent / "samples"
samples.mkdir(exist_ok=True)

wb = Workbook()
ws0 = wb.active
ws0.title = "Overview"
ws0.append(["This tab is intentionally ignored by ingestion (manifest selects tabs)."])

ws = wb.create_sheet("Driver Queries")
ws.append(["query_name", "dialect", "sql"])
ws.append([
    "weight_classification",
    "postgres",
    "SELECT p.product_id, p.product_name, "
    "CASE WHEN p.weight_kg > 25 THEN 'heavy' ELSE 'light' END AS weight_class "
    "FROM datalayer.product_dim p",
])
wb.save(samples / "driver_queries.xlsx")

# v2 of the same workbook (threshold 25 -> 30): re-uploaded under the SAME doc
# name in the demo to show versioning + the "how did this driver change" answer.
wb2 = Workbook()
ws0 = wb2.active
ws0.title = "Overview"
ws0.append(["This tab is intentionally ignored by ingestion (manifest selects tabs)."])
ws2 = wb2.create_sheet("Driver Queries")
ws2.append(["query_name", "dialect", "sql"])
ws2.append([
    "weight_classification",
    "postgres",
    "SELECT p.product_id, p.product_name, "
    "CASE WHEN p.weight_kg > 30 THEN 'heavy' ELSE 'light' END AS weight_class "
    "FROM datalayer.product_dim p",
])
wb2.save(samples / "driver_queries_v2.xlsx")

(samples / "driver_dictionary.md").write_text("""# Driver Dictionary — Product Weight Drivers (v1)

## Heavy Products
The Heavy Products driver groups products whose shipping weight exceeds the
logistics threshold. Heavy products require pallet handling, freight carriers,
and incur higher fulfilment cost per unit. The threshold is owned by the
Logistics team and reviewed quarterly.

## Light Products
Light products fall at or below the logistics threshold and ship via standard
parcel carriers. They qualify for same-day dispatch from all regional hubs.

## Notes for admins
The classification is computed nightly in the warehouse from the product
master weight attribute. If a product looks misclassified, verify its weight
in the product master before raising a data issue.
""")
print("samples written")
