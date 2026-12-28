# Saved messages for the joint checkout rehearsal (M2-48b, #155)

`JointCheckoutRehearsalTest` plays CP (Customer-Portal #62) with these files. They follow the PP contract v0.6
(`Milestone1/ApiContractProviderPortal.md` §1.2, §4.3, §4.5, §4.8, §4.10). They are not copied from PP code, so a wrong
field on PP's side is not mirrored.

- `cp/`: what CP sends to PP (PP-08, PP-04, PP-06b).
- `partners/`: the saved answers of CP-04 (membership) and the Discount Service.
- `expected/`: what PP must answer. `"*"` means any value that is present and not null.

`{{name}}` is filled in by the test: IDs of the run, dates 30 days ahead, and the amounts PP quoted.
