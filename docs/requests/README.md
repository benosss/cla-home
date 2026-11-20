# Requests to the integrator

Builders don't edit integrator-owned files (`core/`, `AppGraph`, `ClaHomeApp`, `HomeActivity`, the manifest, build files, `proguard-rules.pro`, `docs/CONTRACTS.md`, `docs/PERMISSIONS.md`; see `docs/CONTRACTS.md` section 1).
If you need a change there, append it to the file for your area:

- `docs/requests/ui.md`
- `docs/requests/car.md`
- `docs/requests/media.md`
- `docs/requests/system.md`

Create the file if it doesn't exist. Add one section per request, newest last:

```markdown
## <short title>

- **Status:** open
- **What:** the exact change (signature, field, dependency coordinates, manifest entry, keep rule).
- **Why:** the SPEC/DESIGN requirement it serves, or what breaks without it.
- **Workaround until then:** what you do meanwhile (e.g. a private helper in your package).
```

Keep working while it's open. Don't block on it, and don't change the contract locally. The integrator sets **Status** to `done` (with the commit) or `declined` (with the reason).
