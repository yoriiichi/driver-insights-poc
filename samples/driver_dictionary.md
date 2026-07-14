# Driver Dictionary — Product Weight Drivers (v1)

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
